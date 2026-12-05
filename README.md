<div align="center">

![STS1 Engine Solver v2.0 Banner](docs/images/banner.jpg)

# STS1 Engine Solver v2.0

**《杀戮尖塔 1》Gen-3 四核真引擎沙盒战斗求解器 & 游戏内一键全自动爬塔 AI**

[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-8%20(1.8%20Bytecode)-orange.svg)](#从源码构建)
[![ModTheSpire](https://img.shields.io/badge/ModTheSpire-3.30.0+-blue.svg)](#安装与使用)
[![Slay the Spire](https://img.shields.io/badge/Slay%20the%20Spire-A0~A20%20Heart-purple.svg)](#实测性能与表现)

</div>

---

## ✨ 项目简介

**STS1 Engine Solver** 是一款面向《杀戮尖塔 1》（Slay the Spire）的**零近似、真引擎镜像沙盒战斗求解与游戏内全自动爬塔 Mod**。

与传统“手写简化规则模拟器”不同，本项目直接将真实游戏运行时的进程级静态状态与对象图克隆到**多个完全隔离的 ClassLoader 沙盒**中，直接执行游戏原版（及已安装 Mod 经 ModTheSpire 织入后的）真实字节码来搜索最优出牌路线，因此：

- **零规则漂移**：所有卡牌、遗物、药水、怪物意图、RNG 种子推进与隐藏结算顺序均 100% 由真实引擎执行；
- **天然兼容内容 Mod**：无需维护手写卡牌/怪物表，绝大多数新增卡牌/遗物/怪物的 Mod 可开箱即用；
- **主线程 0 掉帧**：后台 4 核异构搜索并行计算（4,500 ~ 8,400 节点/秒），主线程仅做毫秒级回放验真与丝滑执行。

---

## 🚀 核心特性（v2.0）

### 1. Gen-3 四核异构真引擎战斗求解器
- **4 核隔离 ClassLoader 并行沙盒 (`[BAL, TEMPO, AGGRO, TEMPO]`)**：4 个独立搜索核同时探索不同战术风格与药水配额，零锁竞争、动画/骨骼零深拷贝镜像（长跑无内存泄漏与吞吐衰减）：
  - **W0（0 药稳健核）**：优先零药水无伤/低伤通关；
  - **W1（1 药中速节奏核）**：单药水精准保血与攻防转换，防残血暴毙；
  - **W2（激进抢血斩杀核）**：高倍压血与多怪集火减员，专克强攻/高成长精英与 Boss；
  - **W3（全药超深节奏核）**：高压 Boss/碎心战放开药水上限寻找唯一胜路。
- **3 档实机自适应怪物原型参数 & 专项机制认知**：按当前房间怪物原型自动切换 **强攻抢杀组**（奴隶贩子三人组/觉醒者/拜蛇术士/盾矛/双圆球行者）、**高危破防壁垒组**（扎人的书/第一勇士/地精首领/天罚/八体甜圈/史莱姆老大/六火亡魂/三哨卫）、**中速长线节奏组**（腐化之心/蛇花/乐加维林/收藏家）权重，并内建对 **觉醒者一阶段好奇 (`Curiosity`)**、**三只小黑复活 (`Life Link / Regrow`)**、**扎人的书痛击伤痕 (`Painful Stabs`)**、**巨型头颅迟缓 (`Slow`)**、**地精大块头激怒 (`Anger`)**、**永久/临时降攻 (`Disarm / Malaise / Piercing Wail`)**、**观者姿态与以手拒之 (`BlockReturnPower`)**、**故障机器人冰电黑球平衡**、**静默猎手高毒催化剂与无实体控回合** 等机制的精准评估。
- **严格主沙盒验真与防偏离**：所有后台候选路线均在主线程隔离沙盒内逐拍验真（含手牌/网格/发现三选一弹窗应答与 RNG 校验），实时执行若发生偏离立即自动重算。

### 2. 游戏内「一键全自动爬塔」（v2.0 新增，默认关闭）
面板顶部提供独立 **[自动爬塔：关 / 开]** 开关，兼顾手操辅助与全自动挂机两类玩家：
- **默认关闭**：日常游玩仅做战斗算牌提示 / 手动点击自动出牌，绝不抢占局外操作；
- **一键开启**：从第 0 层涅奥祝福开始，自动接管整局闭环：
  - **动态规划（DP）全图路径规划**：基于真实 `AbstractDungeon.map` 有向无环图，综合当前血量、金币、幕数与楼层动态权衡精英/篝火/商店/事件，兼容飞翼靴；
  - **A20 实证抓牌与流派协同**：四职业专属协同构筑策略（含静默第 1 幕可持续输出保障、故障第 2 幕起精准补齐 `扩容 / 回响形态 / 漆黑`、铁甲消耗力量与观者姿态舞，支持歌颂碗及未知 Mod 卡兜底）；
  - **全界面自动化**：战利品拾取、Boss 遗物三选一、篝火（回血/敲牌/举重/挖宝/删牌）、商店（删诅咒/基础牌 → 核心遗物 → 精简核心牌 → 优质药水）、网格选牌、涅奥祝福及全幕事件双语安全评估；
  - **安全可控与防卡死看门狗**：随时点击开关即可接管，查看牌堆/设置时不打断，通关或阵亡自动停机。

### 3. 现代化悬浮面板 & 药水精细控制
- **ModernPanel 交互面板**：支持自由拖拽、缩放、折叠、深浅主题与透明度调节；按回合展开动作胶囊，点击任意步即可执行至该步。
- **药水逐槽策略**：点击顶部 `[药水]` 可为每瓶药水单独设置 `智能 / 保护禁用 / 强制使用`，并支持房型感知省药（普通小怪房健康血线优先省药留给精英/Boss）。

---

## 🏗️ 系统架构

![STS1 Engine Solver Architecture](docs/images/architecture.jpg)

```mermaid
flowchart LR
    A["游戏主线程 (0ms 卡顿)<br/>ModernPanel 悬浮面板 / AutoClimb 状态机"] --> B["根状态捕获 & 零拷贝隔离镜像<br/>World.captureLive() + ClonePolicy"]
    B --> C1["W0: 0药稳健核"]
    B --> C2["W1: 1药中速节奏核"]
    B --> C3["W2: 激进抢血核"]
    B --> C4["W3: 全药节奏核"]
    C1 & C2 & C3 & C4 --> D["主沙盒逐拍回放验真<br/>HybridVerifier + Digest/RNG 校验"]
    D --> E["游戏原生入口自动执行<br/>Gameplay Autopilot / 选牌弹窗应答"]
```

---

## 📊 实测性能与表现

所有数据均在《杀戮尖塔》自带 **Java 8 JRE (`1.8.0_144`)** + 真实游戏引擎字节码下实测：

- **搜索吞吐**：`4,400 ~ 8,440 节点/秒`（4 核并行，主线程渲染 p50 = `4ms` 无掉帧）
- **对象图分叉速度**：`4.9 μs/fork`（相比通用深拷贝提速 `9.56×`，正确性校验 `0` 失败）
- **稳定性**：连续 `200+` 局 A0~A20 全程整局压测 **`0` 异常崩溃**，无内存泄漏与搜速衰减
- **A20 碎心实战能力**：四职业均已具备独立 A20 第 4 幕 53 层碎心通关能力（观者稳定 `94%`，故障机器人 `60%`，铁甲战士与静默猎手 `50%+`）

---

## 📦 安装与使用

### 方式一：直接下载 Release（推荐）
1. 通过 Steam 创意工坊订阅并启用 **ModTheSpire** 与 **BaseMod**；
2. 从本仓库 [Releases](../../releases) 下载最新 `sts1-engine-solver.jar`；
3. 将 `sts1-engine-solver.jar` 放入游戏目录的 `mods/` 文件夹（如 `D:\Steam\steamapps\common\SlayTheSpire\mods\`）；
4. 启动 ModTheSpire，勾选 **BaseMod** 与 **STS1 Engine Solver v2.0** 进入游戏。

### 游戏内操作说明
- **战斗辅助（默认模式）**：进入战斗出牌阶段自动在右上角面板计算并展示逐回合最优路线，可点击动作胶囊执行到指定步、点击 `执行本回合`，或开启 `全自动` 自动打牌；
- **全自动爬塔（v2.0）**：在任意游戏内界面（含第 0 层涅奥祝福）点击面板顶部 **`[自动爬塔：关]`** 切换为 **`[自动爬塔：开]`** 即可全程托管爬塔；随时点击按钮或关闭 `[求解器：关]` 立即接管；
- **药水策略**：点击顶部 `[药水]` 可对每瓶药水单独设置 `智能 / 保护禁用 / 强制使用`。

---

## 🛠️ 从源码构建

### 环境要求
- Windows PowerShell 5.1+
- JDK 8 ~ 21（构建脚本自动使用 `--release 8` 编译为 Java 8 字节码，兼容游戏内置 JRE `1.8.0_144`）
- 正版《杀戮尖塔》（含 `desktop-1.0.jar`）及 Steam 创意工坊 `ModTheSpire.jar`、`BaseMod.jar`

```powershell
# 编译全部源码并打包至 mod/sts1-engine-solver.jar
.\tools\build.ps1

# 安装到游戏 mods/ 目录
.\tools\install.ps1
```

---

## 📂 目录结构

```text
sts1-engine-solver/
├── src/main/java/
│   ├── sts1solver/
│   │   ├── SolverMod.java          # ModTheSpire 入口与帧钩子
│   │   ├── Gameplay.java           # 战斗状态机、自动出牌与防偏离保护
│   │   ├── autoclimb/              # v2.0 游戏内全自动爬塔（DP 选路 / 抓牌 / 商店 / 事件 / 篝火）
│   │   ├── search/                 # Gen-3 异构搜索、启发式评估、BossSplit 与 HybridVerifier 验真
│   │   ├── parallel/               # 4 核隔离 ClassLoader 沙盒池与线程调度
│   │   ├── mirror/                 # 零拷贝对象图深拷贝、StaticOverlay 与动画静音镜像
│   │   ├── drive/                  # 真引擎合法动作枚举与弹窗应答驱动
│   │   ├── bench/                  # 实机难局自动录像（FightRecorder）
│   │   └── ui/                     # 现代化悬浮面板（ModernPanel / HUD / 药水策略）
│   └── combatsolver/sts1/          # 快速提案桥接层
├── resources/                      # ModTheSpire.json & 静态可变槽位清单
├── tools/                          # 构建与安装脚本（build.ps1 / install.ps1 / save-backup.ps1）
├── docs/                           # 引擎设计、隔离机制文档与 README 配图
├── LICENSE                         # MIT License
└── THIRD-PARTY-NOTICES.md          # 第三方架构致谢与版权声明
```

---

## 📄 开源许可与致谢

- 本项目采用 **MIT License** 开源，详见 [LICENSE](LICENSE)。
- 架构思路参考与第三方声明详见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
- 本仓库**不包含**任何《杀戮尖塔》游戏本体文件或创意工坊依赖 JAR，编译时需自行引用本地正版游戏目录。
