package com.infinitestats.util.diag;

/**
 * 判定链中单个步骤 / 整条链的结论。
 * <ul>
 *   <li>{@link #PASS}：这一步通过（或整条功能生效）；</li>
 *   <li>{@link #SKIP}：前置条件不满足（没加点 / 配置关闭 / 目标类型不符），不算错误；</li>
 *   <li>{@link #DENY}：被外部因素拒绝或取消（闪避 / 格挡 / 事件被别家取消）；</li>
 *   <li>{@link #ERROR}：抛异常（始终输出日志）。</li>
 * </ul>
 */
public enum Outcome {
    PASS, SKIP, DENY, ERROR
}
