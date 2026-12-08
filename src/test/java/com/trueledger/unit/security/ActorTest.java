package com.trueledger.unit.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.trueledger.common.user.Actor;
import com.trueledger.common.user.Role;
import com.trueledger.transfer.service.RequestMeta;

class ActorTest {

    private static final UUID RIYA = UUID.randomUUID();
    private static final UUID ARJUN = UUID.randomUUID();

    @Test
    void customerAccessesOnlyOwnAccounts() {
        Actor riya = Actor.customer(RIYA);

        assertThat(riya.canAccess(RIYA)).isTrue();
        assertThat(riya.canAccess(ARJUN)).isFalse();
        assertThat(riya.canAccess(null)).as("system account (no owner)").isFalse();
        assertThat(riya.isPrivileged()).isFalse();
    }

    @Test
    void adminAndSystemAccessEverything() {
        for (Actor actor : new Actor[] {Actor.admin(ARJUN), Actor.SYSTEM}) {
            assertThat(actor.isPrivileged()).isTrue();
            assertThat(actor.canAccess(RIYA)).isTrue();
            assertThat(actor.canAccess(null)).isTrue();
        }
    }

    @Test
    void onlySystemHasNoUserId() {
        assertThatThrownBy(() -> new Actor(null, Role.CUSTOMER)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Actor(null, Role.ADMIN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Actor(RIYA, Role.SYSTEM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Actor(RIYA, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void requestMetaFailsClosedWithoutAnActor() {
        assertThatThrownBy(() -> new RequestMeta(null, "key")).isInstanceOf(NullPointerException.class);
        assertThat(RequestMeta.system().initiatedBy()).isNull();
        assertThat(new RequestMeta(Actor.customer(RIYA), "k").initiatedBy()).isEqualTo(RIYA);
    }
}
