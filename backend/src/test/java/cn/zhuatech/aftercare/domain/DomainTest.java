package cn.zhuatech.aftercare.domain;

import static cn.zhuatech.aftercare.domain.WorkOrderFlow.*;

/** 无外部依赖的内核测试；不是系统验收。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public final class DomainTest {
    private static int checks;

    public static void main(String[] args) {
        SpareBalance b = new SpareBalance(10, 0, 0, 0, 0, 0).ship(8).consume(5).receiveReturn(3);
        verify(b.held() == 0 && b.pendingInspection() == 3 && !b.allShippedAccountedFor());
        SpareBalance done = b.inspect(2, 1);
        verify(done.restocked() == 2 && done.writtenOff() == 1 && done.allShippedAccountedFor());
        fails(() -> done.inspect(1, 0));
        fails(() -> done.consume(1));
        fails(() -> done.receiveReturn(1));
        fails(() -> done.ship(3));
        fails(() -> b.inspect(Long.MAX_VALUE, Long.MAX_VALUE));
        fails(() -> new SpareBalance(1, 1, Long.MAX_VALUE, 1, 0, 0));
        fails(() -> done.ship(0));
        SpareBalance large = new SpareBalance(Long.MAX_VALUE, Long.MAX_VALUE, 0, 0, 0, 0);
        verify(large.consume(Long.MAX_VALUE).allShippedAccountedFor());
        Snapshot initial = new Snapshot(State.NEW, 0, null, null);
        fails(() -> apply(initial, 0, Action.CLOSE, Role.REVIEWER, "r", null, "核对", true));
        Snapshot assigned =
                apply(initial, 0, Action.ASSIGN, Role.DISPATCHER, "d", "e", "派工", false);
        fails(() -> apply(assigned, 0, Action.ACCEPT, Role.ENGINEER, "e", null, "接单", true));
        fails(() -> apply(assigned, 1, Action.ACCEPT, Role.ENGINEER, "other", null, "接单", true));
        Snapshot accepted =
                apply(assigned, 1, Action.ACCEPT, Role.ENGINEER, "e", null, "接单", false);
        Snapshot declined =
                apply(assigned, 1, Action.DECLINE, Role.ENGINEER, "e", null, "排期冲突", false);
        verify(declined.state() == State.NEW && declined.engineerId().isEmpty());
        fails(
                () ->
                        apply(
                                assigned,
                                1,
                                Action.DECLINE,
                                Role.ENGINEER,
                                "other",
                                null,
                                "越权退回",
                                false));
        fails(() -> apply(accepted, 2, Action.DECLINE, Role.ENGINEER, "e", null, "已接单", false));
        Snapshot reassigned =
                apply(declined, 2, Action.ASSIGN, Role.DISPATCHER, "d", "other", "重新派单", false);
        verify(reassigned.state() == State.ASSIGNED && reassigned.engineerId().equals("other"));
        Snapshot running = apply(accepted, 2, Action.START, Role.ENGINEER, "e", null, "开工", false);
        fails(() -> apply(running, 3, Action.SUBMIT, Role.ENGINEER, "e", null, "未交备件", false));
        Snapshot waiting =
                apply(running, 3, Action.WAIT_PARTS, Role.ENGINEER, "e", null, "缺件", false);
        Snapshot resumed = apply(waiting, 4, Action.RESUME, Role.ENGINEER, "e", null, "到件", false);
        Snapshot submitted =
                apply(resumed, 5, Action.SUBMIT, Role.ENGINEER, "e", null, "维修报告", true);
        fails(() -> apply(submitted, 6, Action.CLOSE, Role.REVIEWER, "e", null, "自审", true));
        fails(() -> apply(submitted, 6, Action.CLOSE, Role.REVIEWER, "r", null, "未闭环", false));
        Snapshot returned =
                apply(submitted, 6, Action.RETURN, Role.REVIEWER, "r", null, "补充资料", false);
        verify(returned.state() == State.IN_PROGRESS && returned.submittedBy() == null);
        Snapshot closed = apply(submitted, 6, Action.CLOSE, Role.REVIEWER, "r", null, "复核通过", true);
        verify(closed.state() == State.CLOSED && initial.version() == 0 && assigned.version() == 1);
        fails(() -> apply(closed, 7, Action.ASSIGN, Role.DISPATCHER, "d", "new", "重派", true));
        for (Action action : Action.values()) {
            fails(() -> apply(closed, 7, action, Role.ENGINEER, "e", null, "关单后", true));
        }
        System.out.println(
                "PASS "
                        + checks
                        + " domain assertions; no HTTP/database/payment acceptance claimed.");
    }

    private static void verify(boolean valid) {
        if (!valid) {
            throw new AssertionError("断言失败");
        }
        checks++;
    }

    private static void fails(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException expected) {
            checks++;
            return;
        }
        throw new AssertionError("非法操作未拒绝");
    }
}
