# 手机调试连接信息

只记录固定的部分。**端口每次重开无线调试都会变，不要在文件里写死端口，用的时候现问现连。**

## 无线调试

- IP：`20.11.40.95`（手机所在网段 20.11.x，与本机以太网 20.11.15.111 同段）
- 端口：随机，每次在手机「开发者选项 → 无线调试」页面查看，形如 `20.11.40.95:34635`
- 配对端口 ≠ 连接端口。首次配对用页面上的配对码和配对端口：
  `adb pair 20.11.40.95:<配对端口> <配对码>`
- 连接：`adb connect 20.11.40.95:<连接端口>`

## 设备

- 型号 `25060RK16C`，product/device = `dali`，序列号 `OVMZH6GM5DUSINHE`

## 为什么不用 mDNS 自动发现

Android 11+ 的无线调试会通过 mDNS 广播 `_adb-tls-connect._tcp`，理论上 `adb mdns services`
可以直接列出地址和端口，端口变了也能自动跟上。但本网段（20.11.x 企业网）多播被交换机/AP
隔离，`adb mdns services` 持续返回空列表。所以端口变化时只能人工读页面，不要浪费时间扫端口。

## 已知不可用

- USB 直连：多次重连后设备从 `adb devices` 消失，`Get-PnpDevice` 只剩 USB Composite Device
- 脚本点击 UI：Android 17 对 `inject_events` 拒绝授权，`input tap` / `keyevent` 均失败，只能 `am start` + `screencap`

## 安装

当前装的是正式签名的 release 包（见 release-signing 相关说明），不再用 debug 包覆盖。