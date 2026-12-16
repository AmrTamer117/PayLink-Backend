package com.paylink.payment.command;

/**
 * GoF Command pattern interface (Pattern #6) encapsulating a single payment operation
 * so schedulers and invokers execute work uniformly without embedding outcome branching logic.
 */
public interface PaymentCommand {

    /**
     * Executes this payment command.
     */
    void execute();
}
