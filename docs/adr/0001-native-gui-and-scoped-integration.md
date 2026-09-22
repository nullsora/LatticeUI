# 使用原生 GUI 绘制与限定范围的界面接入

Status: accepted

LatticeUI 使用 Minecraft 的 Screen／AbstractContainerScreen 与 GuiGraphics 作为绘制基础，以 Kotlin 实现轻量模块能力，必要的原版衔接可使用 Java。接入优先采用可覆盖方法和 NeoForge 事件；原版私有逻辑造成的缺口允许集中、条件化的 Mixin，只有本体接管的界面才改变行为。

选择原生能力是为了直接复用物品、文字、纹理和容器交互机制；不引入另一套通用 UI 渲染框架，也不复制维护整份原版容器界面实现。代价是需要对坐标相关注入路径做版本适配与回归验证；这不等于已证明未来多容器协议可行。
