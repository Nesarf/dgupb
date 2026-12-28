# dsh-termux-surfaces

一个 DSH 插件：把 **这台 Debian-in-Termux 机器上的三层执行世界**做成一个模型可调用的工具 `shell_surfaces`。

灵感来自 [`Nesarf/dsh-shell-surfaces`](https://github.com/Nesarf/dsh-shell-surfaces)（那个是 Windows/WSL 向的），但这一台是安卓手机里的 PRoot Debian，所以面的构成完全不同。

## 为什么需要它

同一个命令在这台机器上可能存在三份，行为各不一样：

| 世界 | 是什么 | 典型内容 |
|---|---|---|
| `debian` | 插件和 harness 自己所在的 PRoot rootfs | apt、glibc、`/usr/bin`、bash/dash/zsh/fish/tcsh/mksh/ksh/busybox |
| `termux` | 安卓那侧的 Termux userland，同一台设备、另一个 libc | clang/NDK、php、ruby、lua、python 3.14、node 26、`$PREFIX`、`/sdcard` |
| `android` | `/system/bin`，也就是手机本身 | `getprop`、`cmd`、`pm`、`input`、`logcat` |

`termux` 的 `python` 和 `debian` 的 `python3` 不是同一个二进制；在错误的层里跑，得到的是 `command not found`，或者更糟——同名但行为不同的程序。这个工具把「世界」变成一个显式参数，并给每个面配上它该有的环境（`PATH`、`HOME`、`PREFIX`、`TMPDIR`、`LD_LIBRARY_PATH`）。

## 面（surfaces）

15 个面，按世界分组：

- **debian shell**：`bash` `dash` `zsh` `fish` `tcsh` `mksh` `ksh` `busybox`
- **debian 解释器**：`python` `perl` `node`
- **termux**：`termux`（Termux 的 bash + 它的 PATH/`$PREFIX`，可以在里面调 `clang`/`php`/`ruby`/`pkg`）
- **android**：`android`（`/system/bin/sh` + 安卓 PATH）
- **终端**：`pty`（真伪终端，可回话）、`tmux`（调用结束后仍活着的终端，可复用、可抓屏）

面的存在性是**探测出来的**：`executable(spec.exe)` 通过就是 present，否则报告"在哪里找过"。换一台机器（比如纯 Linux 服务器）它会自己缩表。

## 安装

```bash
# 本地路径安装（开发时用，pnpm 会做成 link，改代码即刻生效）
dsh plugin --profile <profile> add /root/workspace/dgupb/dsh-termux-surfaces

# 装成一个可以单独打开的 GUI 来试
dsh plugin --profile st add /root/workspace/dgupb/dsh-termux-surfaces
dsh --profile st --port 3099
```

> 前置：`dsh plugin` 需要 PATH 上有 pnpm。这台机器上已经用 `corepack enable pnpm` 装好了（12.18.0）。

## 用法

```
shell_surfaces(action="surfaces")                          # 这台机器上有什么，路径找过哪儿
shell_surfaces(action="versions")                          # 每个面自报版本
shell_surfaces(action="run", surface="bash",  command="ls -la")
shell_surfaces(action="run", surface="dash",  command="[[ 1 = 1 ]]")            # 会失败，这正是它的用处
shell_surfaces(action="run", surface="python", command="import sys; print(sys.version)")
shell_surfaces(action="run", surface="termux", command="clang --version && ls /sdcard")
shell_surfaces(action="run", surface="android", command="getprop ro.product.model")
shell_surfaces(action="run", surface="pty", command="apt install -y jq", send=["y\n"])
shell_surfaces(action="run", surface="tmux", command="top", keep=True, terminal="watch")
shell_surfaces(action="terminals")                         # 列出保留的 tmux 会话
shell_surfaces(action="terminals", kill=True)              # 全关掉
```

### 持久会话

传 `session` 就得到一个跨调用存活的 shell（`cd`、export 的变量都留着）：

```
run(surface="bash", session="build", command="cd /root/project && export CI=1")
run(surface="bash", session="build", command="echo $CI:$(pwd)")   # → 1:/root/project
```

实现方式和参考仓库一样：每条命令后写一个随机 nonce 标记行，`printf '\n__DSS_<nonce>__%s\n' "$?"`，读到标记就知道这条命令结束、退出码是多少。会话按 `(agent, surface, name)` 区分，30 分钟空闲自动回收，插件卸载时全关。

`fish` 没有会话——它把管道 stdin 当脚本文件、等 EOF 才执行，这是它自己的设计，不是缺陷。`pty`、`tmux`、解释器和 `android` 也没有。

### 控制台与终端

- `pty`：Python 的 `pty.fork` 开一个真终端，`send` 是"人接下来会敲的东西"（`\n` = 回车），输出剥掉 ANSI。用来对付 `isatty` 为假就罢工的程序（`apt` 的确认、REPL、`top`）。
- `tmux`：`send-keys -l` 把命令原样敲进一个 detached 会话，等它稳定后 `capture-pane` 抓屏。`keep=True` 保留会话，下次用同名 `terminal` 接着敲——TUI 的状态、跑着的服务都在。退出码这里拿不到，工具会如实说 `null`，而不是编一个。

## 设计取舍

- **一个工具而不是十五个**：十五个工具的描述预算能说完同一件事三遍。
- **结果只返回一个 `message`**：`stdout`/`stderr` 不再额外放一份，否则同一段文字要让调用方付两次 token。结构化字段只留 `ok`/`surface`/`exitCode`/`durationMs`/`timedOut`/`truncated`/`session`。
- **命令永远是一个参数**：`argv` 由表构造，调用方的引号不会被第二层再解析一次。
- **超时是超时**：不伪装成失败，已收到的输出照样带回。
- **失败是结果不是异常**：面不存在、命令为空、会话不支持，都返回一句能读的话。

## 验证

```bash
node test/self-test.mjs     # 70 项：表结构、每个面实跑、dash 拒绝 bash-ism、会话保状态、pty 回话、tmux 抓屏、版本、报告
```

2026-11-11 在本机跑过一遍：15 个面全 present，70 passed / 0 failed。

## 已知边界

- **没有后台任务**：没接 `jobs` 服务，长时间作业请用 `tmux keep=True` 或者自己起 `nohup`。
- **没有 ssh/容器面**：这台机器没有 `~/.ssh/config`，也没有 docker/podman。
- **`send` 是定时的，不是交互的**：`settle_ms` 之后按顺序敲，不能"看到提示再回答"。真需要那种交互，`tmux` + 分几次调用更合适。
- **`android` 面受系统限制**：`cmd battery` 之类的服务在普通 uid 下不可用，`getprop`/`cmd -l`/`pm list packages` 可用。
- **tmux 抓的是屏幕不是流**：滚出可视区的内容靠 `-S -2000` 兜底，不是无限的。

## 文件

| 路径 | 作用 |
|---|---|
| `lib/index.js` | 工具本体：一个 `shell_surfaces`、描述、输出契约、分支 |
| `lib/surfaces.js` | 表：三个世界、每个面的 exe/argv/env/会话形状/版本命令 |
| `lib/runner.js` | argv 构造、带预算的输出收集、超时处理 |
| `lib/sessions.js` | 持久 shell 池：marker 协议、串行化、空闲回收 |
| `lib/console.js` | `pty` 与 `tmux` 两个终端面 |
| `lib/pty_runner.py` | 真伪终端：`pty.fork`、定时投喂、ANSI 剥离、JSON 回报 |
| `test/self-test.mjs` | 不需要宿主的自测 |
| `cordis.patch.yml` | bundle 补丁：注册这一行 |

## 许可

MIT。
