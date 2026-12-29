# PortLens 采集器

`scan.cpp` 仅将单次 USB 枚举与无线电量查询结果转换成一行 UTF-8 JSON。程序读完即退出，无需托盘程序常驻。

在 Windows x64 PowerShell 中运行 `.\build.ps1` 可重建 `scan.exe`。默认查找同级项目 PORTLENS 使用的 Zig 0.14.1，再尝试 PATH 中的 Zig。也可用 `.\build.ps1 -ZigExe 'D:\zig\zig.exe'` 指定编译器位置。运行时不需要 Zig 或相邻项目。

- `devices` 按 USB 树的深度优先顺序排列。设备数不含 `hub` 为真的集线器，`children` 仅计直接子设备。速率是链路档位。
- `items` 为无线设备列表。仅当 `online` 为真且 `level` 在 0 到 100 之间时显示为当前电量。离线设备的非负数值是上次记录，负值表示没有读数。
- `usbPartial` 和 `batteryPartial` 指示相应扫描是否不完整。个别无线设备没有上报电量时也可能扫描完整。

USB 操作仅查询设备信息。部分无线接收器需发送厂商的状态查询请求，程序不更改设备配置或配对。
