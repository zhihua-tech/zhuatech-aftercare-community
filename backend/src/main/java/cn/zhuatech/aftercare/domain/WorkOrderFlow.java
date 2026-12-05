package cn.zhuatech.aftercare.domain;

import java.util.Objects;

/**
 * 工单业务状态内核；不替代 HTTP 身份认证、数据范围校验和数据库乐观锁。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
public final class WorkOrderFlow {
    public enum State {
        NEW,
        ASSIGNED,
        ACCEPTED,
        IN_PROGRESS,
        WAITING_PARTS,
        PENDING_REVIEW,
        CLOSED
    }

    public enum Action {
        ASSIGN,
        ACCEPT,
        DECLINE,
        START,
        WAIT_PARTS,
        RESUME,
        SUBMIT,
        RETURN,
        CLOSE
    }

    public enum Role {
        DISPATCHER,
        ENGINEER,
        REVIEWER
    }

    public record Snapshot(State state, long version, String engineerId, String submittedBy) {
        public Snapshot {
            Objects.requireNonNull(state, "状态");
            if (version < 0) {
                throw new IllegalArgumentException("版本不能为负");
            }
            if (state != State.NEW && (engineerId == null || engineerId.isBlank())) {
                throw new IllegalArgumentException("已派单必须有负责人");
            }
            if ((state == State.PENDING_REVIEW || state == State.CLOSED)
                    && (submittedBy == null || submittedBy.isBlank())) {
                throw new IllegalArgumentException("待复核和已关闭工单必须有提交人");
            }
        }
    }

    private WorkOrderFlow() {}

    /**
     * 调用者身份须来自服务端认证上下文；关闭前由事务内查询确认备件及必填报告已完成。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
     * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
     */
    public static Snapshot apply(
            Snapshot before,
            long expectedVersion,
            Action action,
            Role role,
            String actorId,
            String assignee,
            String reason,
            boolean closureChecksPassed) {
        Objects.requireNonNull(before);
        Objects.requireNonNull(action);
        Objects.requireNonNull(role);
        if (actorId == null
                || actorId.isBlank()
                || reason == null
                || reason.isBlank()
                || reason.length() > 1000) {
            throw new IllegalArgumentException("操作人和有效操作说明不能为空");
        }
        if (before.version() != expectedVersion || expectedVersion == Long.MAX_VALUE) {
            throw new IllegalStateException("版本冲突，请刷新");
        }
        State target;
        String owner = before.engineerId();
        String submitter = before.submittedBy();
        switch (action) {
            case ASSIGN -> {
                require(
                        role == Role.DISPATCHER
                                && (before.state() == State.NEW
                                        || before.state() == State.ASSIGNED));
                if (assignee == null || assignee.isBlank() || assignee.equals(owner)) {
                    throw new IllegalArgumentException("必须选择不同的有效工程师");
                }
                target = State.ASSIGNED;
                owner = assignee;
            }
            case ACCEPT -> {
                requireEngineer(before, role, actorId, State.ASSIGNED);
                target = State.ACCEPTED;
            }
            case DECLINE -> {
                requireEngineer(before, role, actorId, State.ASSIGNED);
                target = State.NEW;
                owner = "";
                submitter = null;
            }
            case START -> {
                requireEngineer(before, role, actorId, State.ACCEPTED);
                target = State.IN_PROGRESS;
            }
            case WAIT_PARTS -> {
                requireEngineer(before, role, actorId, State.IN_PROGRESS);
                target = State.WAITING_PARTS;
            }
            case RESUME -> {
                requireEngineer(before, role, actorId, State.WAITING_PARTS);
                target = State.IN_PROGRESS;
            }
            case SUBMIT -> {
                requireEngineer(before, role, actorId, State.IN_PROGRESS);
                require(closureChecksPassed);
                target = State.PENDING_REVIEW;
                submitter = actorId;
            }
            case RETURN, CLOSE -> {
                require(
                        role == Role.REVIEWER
                                && before.state() == State.PENDING_REVIEW
                                && !actorId.equals(submitter)
                                && !actorId.equals(owner));
                if (action == Action.CLOSE) {
                    require(closureChecksPassed);
                }
                target = action == Action.RETURN ? State.IN_PROGRESS : State.CLOSED;
                if (action == Action.RETURN) {
                    submitter = null;
                }
            }
            default -> throw new IllegalArgumentException("不支持的工单操作");
        }
        return new Snapshot(target, before.version() + 1, owner, submitter);
    }

    /** 校验办理角色、当前负责人及前置状态。知华科技 https://www.zhuatech.cn/ */
    private static void requireEngineer(Snapshot current, Role role, String actor, State required) {
        require(
                role == Role.ENGINEER
                        && actor.equals(current.engineerId())
                        && current.state() == required);
    }

    /** 非法状态不得前进。知华科技 https://www.zhuatech.cn/ */
    private static void require(boolean allowed) {
        if (!allowed) {
            throw new IllegalStateException("状态或操作条件不允许");
        }
    }
}
