# SIGNING.md — 发布签名密钥的生成与保管

> 说明如何生成、配置、保管 Android 发布签名密钥。
> **密钥丢失将永远无法对已发布应用进行升级**，请严格按此流程操作。

---

## 1. 为什么签名密钥至关重要

Android 用签名证书识别应用身份。同一包名 `com.zhongguan.imageto3d`，
**只有用同一密钥签名的 APK 才能覆盖安装已有版本**。

| 场景 | 后果 |
|---|---|
| 密钥丢失 | 无法发布更新，用户必须卸载重装（丢失所有数据） |
| 密钥泄露 | 他人可发布假冒更新，覆盖你的应用 |
| 换密钥 | 相当于发布一个全新应用，老用户收不到更新 |

Google Play 的 **Play App Signing** 可以缓解（上传密钥丢了还能申请重置），
但自建分发渠道（APK 直发、国内应用商店）没有这层保护。

---

## 2. 生成发布密钥

### 2.1 命令

```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v `
    -keystore imageto3d-release.jks `
    -alias imageto3d `
    -keyalg RSA `
    -keysize 4096 `
    -validity 10000 `
    -dname "CN=Your Name, OU=Your Unit, O=Your Org, L=City, ST=Province, C=CN"
```

执行后会提示输入两遍密码。**建议用同一个强密码**，并立刻记入密码管理器。

### 2.2 参数说明

| 参数 | 建议值 | 理由 |
|---|---|---|
| `-keyalg` | RSA | Android 兼容性最好（EC 也可，但工具链支持不如 RSA 广） |
| `-keysize` | **4096** | 2048 也够用，4096 余量更大；签名体积略增但可忽略 |
| `-validity` | **10000 天**（约 27 年） | Google Play 要求密钥有效至 2033-10-22 之后 |
| `-alias` | 固定一个易记的名字 | 配置里要写，写错就签不出来 |
| `-dname` | **真实信息** | 会写进证书并在系统「应用信息」里对用户可见 |

> `-dname` 不是占位符——它会显示给用户看，用真实信息。

### 2.3 验证生成结果

```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -list -v `
    -keystore imageto3d-release.jks -alias imageto3d
```

应看到 `Validity` 与 `SHA256:` 指纹。**记下 SHA256 指纹**，
将来核对 APK 是否用了正确密钥时要用。

---

## 3. 配置到项目

### 3.1 方式 A：local.properties（本地开发推荐）

```properties
# local.properties（已被 .gitignore 排除，绝不入库）
sdk.dir=D:\\Android\\Sdk

RELEASE_STORE_FILE=D:\\keys\\imageto3d-release.jks
RELEASE_STORE_PASSWORD=你的强密码
RELEASE_KEY_ALIAS=imageto3d
RELEASE_KEY_PASSWORD=你的强密码
```

### 3.2 方式 B：环境变量（CI 推荐）

```powershell
$env:RELEASE_STORE_FILE = "D:\keys\imageto3d-release.jks"
$env:RELEASE_STORE_PASSWORD = "你的强密码"
$env:RELEASE_KEY_ALIAS = "imageto3d"
$env:RELEASE_KEY_PASSWORD = "你的强密码"
.\gradlew.bat :app:assembleRelease
```

CI 里把密码存为 Secret，通过环境变量注入，不要写进流水线配置文件。

### 3.3 构建行为

```kotlin
val hasReleaseSigning =
    listOf(storeFile, storePassword, keyAlias, keyPassword).all { it != null }

if (hasReleaseSigning) {
    signingConfig = signingConfigs.getByName("release")
} else {
    logger.warn("[ImageTo3D] 未配置发布签名，将产出 unsigned APK。...")
}
```

| 配置状态 | 产物 | 能否安装 |
|---|---|---|
| 四项齐全 | `app-release.apk`（已签名） | ✅ |
| 缺任意一项 | `app-release-unsigned.apk` | ❌ |

**缺失时不会中断构建**，只警告——方便未配密钥的开发者跑通编译，
但产物名带 `-unsigned`，一眼能看出没签名。

---

## 4. 验证签名

### 4.1 检查证书

```powershell
& "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --print-certs `
    app\build\outputs\apk\release\app-release.apk
```

期望输出：

```
Signer #1 certificate DN: CN=Your Name, OU=Your Unit, O=Your Org, ...
Signer #1 certificate SHA-256 digest: <与 keytool 记下的指纹一致>
```

### 4.2 确认签名方案

```powershell
& "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify -v `
    app\build\outputs\apk\release\app-release.apk
```

本项目开启了 v1 + v2 + v3：

```
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
```

> minSdk 26 只需要 v2，全开是为了将来降 minSdk 时不踩坑。

---

## 5. 保管规范

### 5.1 三份备份，异地存放

| 位置 | 形式 |
|---|---|
| 本地 | 加密文件（7z + 强密码），放在项目目录之外 |
| 云盘 | 仅存加密后的文件，密码不与文件同存 |
| 离线 | U 盘 / 保险柜，物理隔离 |

**密码单独存进密码管理器**（1Password / Bitwarden / KeePass），
绝不与 `.jks` 文件放在一起。

### 5.2 绝对不要做的事

| 禁止 | 原因 |
|---|---|
| 提交 `.jks` 到 Git | 一旦推送，历史里永远存在（即使后来删除文件） |
| 把密码写进 `.gradle` 文件 | 会随项目一起入库 |
| 在构建脚本里硬编码密钥路径 | 换机器就构建失败（本项目已改为读 properties） |
| 用 debug 密钥发布 | debug 密钥是公开的，任何人都能伪造更新 |
| 多人共用同一个密钥文件 | 无法追溯是谁发布的，泄露风险成倍增加 |

### 5.3 `.gitignore` 检查

确认包含：

```gitignore
*.jks
*.keystore
local.properties
```

验证命令：

```powershell
git check-ignore -v local.properties imageto3d-release.jks
```

两条都应输出匹配的忽略规则。若没有输出，说明没被忽略，**立刻修复**。

### 5.4 万一密钥泄露

1. 立刻更换密钥，用新密钥发布高版本号的更新
2. 若在 Google Play，走 Play App Signing 的上传密钥重置流程
3. 自建渠道只能要求用户卸载重装，并在应用内公告

---

## 6. 本项目当前状态

`local.properties` 里配置的是**一次性测试密钥**：

```
路径   .toolchain/test-release.jks
别名   imageto3d
密码   testpass123    ← 公开的，仅供本地验证签名链路
```

**这个密钥不能用于正式发布。** 它存在的唯一目的是验证
「签名配置 → 构建 → 安装」这条链路是通的。

正式发布前必须：

1. 按 §2 生成自己的密钥
2. 替换 `local.properties` 里的四项配置
3. 删除 `.toolchain/test-release.jks`
4. 按 §5 做三份备份

---

## 7. 发布前检查清单

- [ ] 已生成自己的发布密钥（不是 `test-release.jks`）
- [ ] `keytool -list` 能查到证书，`validity` ≥ 10000 天
- [ ] `local.properties` 四项配置齐全
- [ ] `apksigner verify --print-certs` 显示的 DN 是自己的信息
- [ ] `git check-ignore` 确认 `.jks` 与 `local.properties` 都被忽略
- [ ] 密钥已做三份备份，密码存进密码管理器
- [ ] `assembleRelease` 产物名不含 `-unsigned`
- [ ] 在真机上安装并确认 `versionName` 正确
