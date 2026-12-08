package com.trueledger.common.user;

/**
 * Who is making the current HTTP request. Controllers call it once and pass the {@link Actor}
 * on to services; services never look at the security context themselves.
 */
public interface CurrentUser {

    /** @throws IllegalStateException if the request is not authenticated (a configuration bug) */
    Actor get();
}
