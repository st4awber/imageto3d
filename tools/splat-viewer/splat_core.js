
// 3DGS PLY 解析与 EWA 投影数学（纯函数，可在 node 里单测）
(function (global) {
  'use strict';

  const SH_C0 = 0.28209479177387814;

  // 从二进制 PLY 解析出高斯数组
  // 返回 { count, data: Float32Array(count*14) }
  function parsePly(buffer) {
    const bytes = new Uint8Array(buffer);
    const dv = new DataView(buffer);

    // 找 end_header
    const needle = [0x65, 0x6e, 0x64, 0x5f, 0x68, 0x65, 0x61, 0x64, 0x65, 0x72]; // "end_header"
    let hdrEnd = -1;
    for (let i = 0; i < Math.min(bytes.length - 11, 65536); i++) {
      let ok = true;
      for (let k = 0; k < needle.length; k++) {
        if (bytes[i + k] !== needle[k]) { ok = false; break; }
      }
      if (ok) {
        // 跳到换行
        let j = i;
        while (j < bytes.length && bytes[j] !== 0x0a) j++;
        hdrEnd = j + 1;
        break;
      }
    }
    if (hdrEnd < 0) throw new Error('不是有效的 PLY：找不到 end_header');

    const headerText = new TextDecoder('ascii').decode(bytes.subarray(0, hdrEnd));
    if (headerText.indexOf('format binary_little_endian') < 0) {
      throw new Error('只支持 binary_little_endian 格式');
    }

    let count = 0;
    const props = [];
    const elements = [];
    let cur = null;
    for (const raw of headerText.split('\n')) {
      const line = raw.trim();
      if (line.startsWith('element ')) {
        const p = line.split(/\s+/);
        cur = p[1];
        const c = parseInt(p[2], 10);
        elements.push({ name: cur, count: c });
        if (cur === 'vertex') count = c;
      } else if (line.startsWith('property ')) {
        if (cur === 'vertex') props.push(line.split(/\s+/).pop());
      }
    }

    if (count === 0) throw new Error('PLY 里没有 vertex 元素');

    const REQUIRED = ['x','y','z','f_dc_0','f_dc_1','f_dc_2','opacity',
                      'scale_0','scale_1','scale_2','rot_0','rot_1','rot_2','rot_3'];
    const missing = REQUIRED.filter(function (r) { return props.indexOf(r) < 0; });
    if (missing.length) {
      throw new Error('不是 3D Gaussian Splatting PLY，缺少属性: ' + missing.join(', ') +
                      '（当前属性: ' + props.join(',') + '）');
    }

    // 按属性名定位下标
    const idx = {};
    REQUIRED.forEach(function (r) { idx[r] = props.indexOf(r); });
    const strideFloats = props.length;
    const strideBytes = strideFloats * 4;

    if (hdrEnd + count * strideBytes > bytes.length) {
      throw new Error('文件被截断：期望 ' + (hdrEnd + count * strideBytes) + ' 字节，实际 ' + bytes.length);
    }

    const data = new Float32Array(count * 14);
    for (let i = 0; i < count; i++) {
      const base = hdrEnd + i * strideBytes;
      for (let k = 0; k < 14; k++) {
        data[i * 14 + k] = dv.getFloat32(base + idx[REQUIRED[k]] * 4, true);
      }
    }
    return { count: count, data: data, allProps: props, elements: elements };
  }

  // 四元数 (w,x,y,z) → 3x3 旋转矩阵（行主序 9 个数）
  function quatToMat(qw, qx, qy, qz) {
    const n = Math.sqrt(qw*qw + qx*qx + qy*qy + qz*qz) || 1;
    const w = qw/n, x = qx/n, y = qy/n, z = qz/n;
    return [
      1 - 2*(y*y + z*z), 2*(x*y - w*z),     2*(x*z + w*y),
      2*(x*y + w*z),     1 - 2*(x*x + z*z), 2*(y*z - w*x),
      2*(x*z - w*y),     2*(y*z + w*x),     1 - 2*(x*x + y*y)
    ];
  }

  // 计算包围盒中心与尺度，用于自动取景
  function bounds(data, count) {
    let mnx=1e30,mny=1e30,mnz=1e30,mxx=-1e30,mxy=-1e30,mxz=-1e30;
    for (let i=0;i<count;i++){
      const o=i*14;
      const x=data[o],y=data[o+1],z=data[o+2];
      if(x<mnx)mnx=x; if(x>mxx)mxx=x;
      if(y<mny)mny=y; if(y>mxy)mxy=y;
      if(z<mnz)mnz=z; if(z>mxz)mxz=z;
    }
    return { min:[mnx,mny,mnz], max:[mxx,mxy,mxz],
             center:[(mnx+mxx)/2,(mny+mxy)/2,(mnz+mxz)/2],
             size:[mxx-mnx,mxy-mny,mxz-mnz] };
  }

  global.SplatCore = { parsePly: parsePly, quatToMat: quatToMat,
                       bounds: bounds, SH_C0: SH_C0 };
})(typeof window !== 'undefined' ? window : globalThis);
