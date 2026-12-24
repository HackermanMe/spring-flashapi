package io.github.hackermanme.flashapi.security;

/**
 * Chooses who confirms what an AI agent asks to do. Without such a bean: the user the agent works for.
 * Whoever confirms also needs the right to do it themselves.
 */
@FunctionalInterface
public interface ApprovalPolicy {

    /**
     * @param user        who is about to confirm, empty for a visitor
     * @param requestedBy the user the agent works for, empty for a visitor
     */
    boolean mayApprove(String user, String requestedBy);
}
