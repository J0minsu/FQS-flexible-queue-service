package com.f4.fqs.queue_manage.domain.model;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueueTest {

    @Test
    void 공유_티어_큐는_만들자마자_ACTIVE다() {
        assertThat(Queue.createShared(1L, 1L, "q", "h", 10).getStatus()).isEqualTo(QueueStatus.ACTIVE);
    }

    @Test
    void 끝난_큐는_다른_상태로_갈_수_없다() {
        Queue queue = Queue.createShared(1L, 1L, "q", "h", 10);
        queue.changeStatus(QueueStatus.ENDED, LocalDateTime.now());

        assertThat(queue.getEndedAt()).isNotNull();
        assertThatThrownBy(() -> queue.changeStatus(QueueStatus.ACTIVE, LocalDateTime.now()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 소유자는_tenant_기준이다() {
        Queue queue = Queue.createShared(1L, 99L, "q", "h", 10);

        assertThat(queue.isOwnedBy(1L)).isTrue();
        assertThat(queue.isOwnedBy(99L)).isFalse();
    }
}
