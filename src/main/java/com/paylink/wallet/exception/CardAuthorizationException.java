package com.paylink.wallet.exception;

import com.paylink.common.exception.PayLinkException;

public class CardAuthorizationException extends PayLinkException {

    private static final int UNPROCESSABLE_STATUS = 422;

    public CardAuthorizationException(String message) {
        super(UNPROCESSABLE_STATUS, "CARD_AUTHORIZATION_FAILED", message);
    }
}
