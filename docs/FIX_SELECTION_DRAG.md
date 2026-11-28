# 框选拖拽修复记录

> 反馈：「框选拖拽拖不动，一拖会移动一下就停止，要么框缩小很小」

---

## 根因：pointerInput 的 key 包含可变状态

**问题代码**：

```kotlin
.pointerInput(leftFrac, topFrac, rightFrac, bottomFrac, size) {
    detectDragGestures(onDrag = { change, _ ->
        // ... 更新框 → onChange 触发 → 父组件 recompose
        onChange(newL, newT, newR, newB)
    })
}
```

**连锁反应**：

```
拖动 → onChange 更新 leftFrac 等 state
     → pointerInput 的 key 变化
     → Compose 销毁旧的手势检测器，重建新的
     → 正在进行的拖拽被中断          ← 「拖一下就停」
     → 新检测器的闭包捕获新值，
       startRect 被重新初始化       ← 「框突然缩小」
```

**修复**：key 只放 `size`，可变值改用 `rememberUpdatedState`。

```kotlin
// 用 rememberUpdatedState 让闭包读到最新值，
// 这样就不必把 frac 放进 key
val curLeft by rememberUpdatedState(leftFrac)
val curTop by rememberUpdatedState(topFrac)
val curRight by rememberUpdatedState(rightFrac)
val curBottom by rememberUpdatedState(bottomFrac)

.pointerInput(size) {   // 只有 size 是 key
    detectDragGestures(
        onDragStart = { start ->
            // 从最新 state 读，而非闭包捕获的旧值
            startRect = Rect(curLeft * w, curTop * h, curRight * w, curBottom * h)
        },
        // ...
    )
}
```

---

## 修复的另外两个缺陷

### 1. `coerceIn` 空区间崩溃

角拖拽时 `coerceIn(0f, startRect.right - 8f)`，
当框很窄时 `right - 8f < 0`，**区间非法会抛 IllegalArgumentException**。

```kotlin
// 修复前：区间为负 → 崩溃
cur.x.coerceIn(0f, startRect.right - 8f)

// 修复后：先保证 lo <= hi
fun clamp(v: Float, lo: Float, hi: Float) =
    if (hi < lo) lo else v.coerceIn(lo, hi)
```

### 2. 最小尺寸用固定像素不合理

```kotlin
// 修复前：24px 在窄屏上仍可能拖成细线
val minSize = 24f

// 修复后：取视口短边的 8%，自适应屏幕
val minSize = min(w, h) * 0.08f
```

### 3. 坏状态被跨模式带进来

框选状态改用 `rememberSaveable`，并在切到模型模式时检查：

```kotlin
LaunchedEffect(mode) {
    if (mode == GenerationMode.MODEL && (selR - selL < 0.05f || selB - selT < 0.05f)) {
        // 框退化成一条线，重置为中央 60%
        selL = 0.2f; selT = 0.2f; selR = 0.8f; selB = 0.8f
    }
}
```

---

## 真机验证

| 项 | 结果 |
|---|---|
| 初始状态 | ✅ 中央 60%，不再偏移或成线 |
| 平移 | ✅ `input swipe 720 1400 → 720 1150`，框整体上移 250px，尺寸不变 |
| 角缩放 | ✅ 拖右下角向内，框变小且位置正确，未成线 |

验证截图：`.toolchain/box_init.png` / `box_drag1.png` / `box_resize.png`

---

## 改动文件

```
ui/preview/SelectionOverlay.kt    pointerInput key、clamp、minSize
ui/preview/PreviewScreen.kt       rememberSaveable + 退化重置
.gitignore                        补 *.jks / *.p12 / *.pem
```
