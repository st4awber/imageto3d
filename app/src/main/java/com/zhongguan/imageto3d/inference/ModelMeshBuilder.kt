package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 模型模式：把框选区域三角化成网格（含背面封口）。
 *
 * 与场景点云的区别：
 *  - 只对 mask=1 的像素建网格
 *  - 四边形要求 4 角都在 mask 内，且深度差 < 阈值（避免拉丝）
 *  - 背面封口：边界顶点复制一份到 zBack 平面，与正面边界连成侧壁
 *
 * 能力边界（必须说清）：
 *  这是**半封闭体**，不是水密网格。在 Blender/MeshLab 里能看到实体感，
 *  但**不能 3D 打印** —— 背面只是一个平移的轮廓面，没有真实体积。
 */
object ModelMeshBuilder {

    private const val TAG = "ImageTo3D"

    data class Options(
        val stride: Int = 1,
        /** 深度差阈值，超过则丢弃该四边形。 */
        val depthThreshold: Float = 0.06f,
        /** 背面平面的额外偏移。 */
        val backOffset: Float = 0.08f,
    )

    data class Result(val mesh: MeshData, val stats: SceneBuilder.BuildStats)

    fun build(
        depth: DepthMap,
        source: Bitmap,
        projector: PinholeProjector,
        mask: SelectionMask,
        texture: Bitmap,
        options: Options = Options(),
    ): Result {
        val start = System.currentTimeMillis()
        val step = options.stride.coerceAtLeast(1)
        val dw = depth.width
        val dh = depth.height
        val cols = (dw + step - 1) / step
        val rows = (dh + step - 1) / step

        val indexGrid = IntArray(cols * rows) { -1 }
        val posList = ArrayList<Float>(cols * rows * 3)
        val uvList = ArrayList<Float>(cols * rows * 2)
        val p = FloatArray(3)
        var zMin = Float.MAX_VALUE
        var zMax = -Float.MAX_VALUE

        // ---- 正面顶点 ----
        for (r in 0 until rows) {
            val py = (r * step).coerceAtMost(dh - 1)
            for (c in 0 until cols) {
                val px = (c * step).coerceAtMost(dw - 1)
                if (!mask.isSelected(px, py)) continue
                val d = depth.normalized(py * dw + px)
                projector.project(px.toFloat(), py.toFloat(), d, p)
                indexGrid[r * cols + c] = posList.size / 3
                posList.add(p[0]); posList.add(p[1]); posList.add(p[2])
                if (p[2] < zMin) zMin = p[2]
                if (p[2] > zMax) zMax = p[2]
                uvList.add(px.toFloat() / (dw - 1).coerceAtLeast(1))
                uvList.add(py.toFloat() / (dh - 1).coerceAtLeast(1))
            }
        }

        if (posList.isEmpty()) {
            Log.w(TAG, "model mesh: empty mask")
            val empty = MeshData(FloatArray(0), FloatArray(0), FloatArray(0), IntArray(0), texture)
            return Result(empty, SceneBuilder.BuildStats(0, 0f, 0f, 0f, 0f, 0f, 0L))
        }

        val frontVertexCount = posList.size / 3

        // ---- 正面三角形 ----
        val indexList = ArrayList<Int>(frontVertexCount * 6)
        val isBoundary = BooleanArray(cols * rows)

        fun gridAt(r: Int, c: Int): Int =
            if (r < 0 || c < 0 || r >= rows || c >= cols) -1 else indexGrid[r * cols + c]

        for (r in 0 until rows - 1) {
            for (c in 0 until cols - 1) {
                val i00 = gridAt(r, c)
                val i10 = gridAt(r, c + 1)
                val i01 = gridAt(r + 1, c)
                val i11 = gridAt(r + 1, c + 1)
                if (i00 < 0 || i10 < 0 || i01 < 0 || i11 < 0) continue

                val py0 = (r * step).coerceAtMost(dh - 1)
                val py1 = ((r + 1) * step).coerceAtMost(dh - 1)
                val px0 = (c * step).coerceAtMost(dw - 1)
                val px1 = ((c + 1) * step).coerceAtMost(dw - 1)
                val d00 = depth.normalized(py0 * dw + px0)
                val d10 = depth.normalized(py0 * dw + px1)
                val d01 = depth.normalized(py1 * dw + px0)
                val d11 = depth.normalized(py1 * dw + px1)
                val maxDelta = max(max(abs(d00 - d10), abs(d00 - d01)), max(abs(d11 - d10), abs(d11 - d01)))
                if (maxDelta > options.depthThreshold) continue

                indexList.add(i00); indexList.add(i01); indexList.add(i10)
                indexList.add(i10); indexList.add(i01); indexList.add(i11)
            }
        }

        // ---- 背面顶点 ----
        //
        // 关键：背面 z 用**每个边界顶点自己的 z** 再往外推，
        // 而不是统一的全局 zMin。
        //
        // 为什么：全局 zMin 是最远点（如 -3.3），而某个边界顶点可能在最近处（-0.3），
        // 二者相差 3 米 —— 连出来就是横跨整个模型的巨大斜面，
        // 实测表现为画面四周的深色弧面（严重破面）。
        //
        // 改为 zBack = 自身 z - backOffset 后，侧壁长度恒为 backOffset，
        // 形成一圈薄壳，这才是"半封闭体"应有的样子。
        val backIndexGrid = IntArray(cols * rows) { -1 }
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val idx = gridAt(r, c)
                if (idx < 0) continue
                val boundary = gridAt(r - 1, c) < 0 || gridAt(r + 1, c) < 0 ||
                    gridAt(r, c - 1) < 0 || gridAt(r, c + 1) < 0
                if (!boundary) continue
                isBoundary[r * cols + c] = true
                val ownZ = posList[idx * 3 + 2]
                backIndexGrid[r * cols + c] = posList.size / 3
                posList.add(posList[idx * 3])
                posList.add(posList[idx * 3 + 1])
                // 相机朝 -z，越远离 0 → 减 offset 即更远
                posList.add(ownZ - options.backOffset)
                uvList.add(uvList[idx * 2])
                uvList.add(uvList[idx * 2 + 1])
            }
        }

        // ---- 侧壁：沿边界相邻两格连成四边形 ----
        val sealStart = indexList.size
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (!isBoundary[r * cols + c]) continue
                // 向右邻接
                if (c + 1 < cols && isBoundary[r * cols + c + 1]) {
                    val f0 = gridAt(r, c)
                    val f1 = gridAt(r, c + 1)
                    val b0 = backIndexGrid[r * cols + c]
                    val b1 = backIndexGrid[r * cols + c + 1]
                    if (f0 >= 0 && f1 >= 0 && b0 >= 0 && b1 >= 0) {
                        indexList.add(f0); indexList.add(b0); indexList.add(f1)
                        indexList.add(f1); indexList.add(b0); indexList.add(b1)
                    }
                }
                // 向下邻接
                if (r + 1 < rows && isBoundary[(r + 1) * cols + c]) {
                    val f0 = gridAt(r, c)
                    val f1 = gridAt(r + 1, c)
                    val b0 = backIndexGrid[r * cols + c]
                    val b1 = backIndexGrid[(r + 1) * cols + c]
                    if (f0 >= 0 && f1 >= 0 && b0 >= 0 && b1 >= 0) {
                        indexList.add(f0); indexList.add(f1); indexList.add(b0)
                        indexList.add(f1); indexList.add(b1); indexList.add(b0)
                    }
                }
            }
        }
        val sealTriangles = (indexList.size - sealStart) / 3

        val positions = posList.toFloatArray()
        val uvs = uvList.toFloatArray()
        val indices = indexList.toIntArray()
        val vertexCount = positions.size / 3
        val normals = FloatArray(vertexCount * 3)
        computeNormals(positions, indices, normals)

        val mesh = MeshData(positions, normals, uvs, indices, texture)
        val elapsed = System.currentTimeMillis() - start
        val frontTriangles = (sealStart) / 3

        Log.i(
            TAG,
            "model mesh: v=" + vertexCount + " tri=" + (indices.size / 3) +
                " (front=" + frontTriangles + " seal=" + sealTriangles + ") ms=" + elapsed,
        )

        val stats = SceneBuilder.BuildStats(
            pointCount = vertexCount,
            zMin = zMin,
            zMax = zMax,
            zSpan = if (zMax > zMin) zMax - zMin else 0f,
            nearXSpan = 0f,
            farXSpan = 0f,
            elapsedMs = elapsed,
        )
        return Result(mesh, stats)
    }

    private fun computeNormals(positions: FloatArray, indices: IntArray, normals: FloatArray) {
        normals.fill(0f)
        var i = 0
        while (i + 2 < indices.size) {
            val a = indices[i] * 3
            val b = indices[i + 1] * 3
            val c = indices[i + 2] * 3
            if (a + 2 >= positions.size || b + 2 >= positions.size || c + 2 >= positions.size) {
                i += 3
                continue
            }
            val e1x = positions[b] - positions[a]
            val e1y = positions[b + 1] - positions[a + 1]
            val e1z = positions[b + 2] - positions[a + 2]
            val e2x = positions[c] - positions[a]
            val e2y = positions[c + 1] - positions[a + 1]
            val e2z = positions[c + 2] - positions[a + 2]
            val nx = e1y * e2z - e1z * e2y
            val ny = e1z * e2x - e1x * e2z
            val nz = e1x * e2y - e1y * e2x
            for (v in intArrayOf(a, b, c)) {
                normals[v] += nx
                normals[v + 1] += ny
                normals[v + 2] += nz
            }
            i += 3
        }
        var j = 0
        while (j < normals.size) {
            val len = sqrt(normals[j] * normals[j] + normals[j + 1] * normals[j + 1] + normals[j + 2] * normals[j + 2])
            if (len > 1e-8f) {
                normals[j] /= len; normals[j + 1] /= len; normals[j + 2] /= len
            } else {
                normals[j + 2] = 1f
            }
            j += 3
        }
    }
}
