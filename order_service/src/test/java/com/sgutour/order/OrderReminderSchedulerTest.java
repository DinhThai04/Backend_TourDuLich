package com.sgutour.order;

import com.example.booking_service.notification.ReminderPlanner;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderReminderSchedulerTest {

    @Test
    void dispatchRemindersHasScheduledAndShedLockAnnotations() throws Exception {
        Method method = OrderReminderScheduler.class.getMethod("dispatchReminders");
        Scheduled scheduled = method.getAnnotation(Scheduled.class);
        SchedulerLock lock = method.getAnnotation(SchedulerLock.class);

        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelayString()).contains("order.reminders.interval-ms");
        assertThat(lock).isNotNull();
        assertThat(lock.name()).isEqualTo("order_reminder_dispatch");
    }

    @Test
    void dispatchRemindersPaginatesAllPagesInLiveMode() {
        ReminderPlanner planner = mock(ReminderPlanner.class);
        when(planner.dispatch(any()))
                .thenReturn(new ReminderPlanner.Result(false, 2, 1, 1, 0, 1, 0, 10, true, 0))
                .thenReturn(new ReminderPlanner.Result(false, 1, 1, 0, 1, 0, 0, 25, false, 0));

        var scheduler = new OrderReminderScheduler(planner, 2);
        scheduler.dispatchReminders();

        ArgumentCaptor<ReminderPlanner.Request> captor = ArgumentCaptor.forClass(ReminderPlanner.Request.class);
        verify(planner, times(2)).dispatch(captor.capture());
        List<ReminderPlanner.Request> requests = captor.getAllValues();

        assertThat(requests.get(0)).isEqualTo(new ReminderPlanner.Request(false, 2, 0));
        assertThat(requests.get(1)).isEqualTo(new ReminderPlanner.Request(false, 2, 10));
    }

    @Test
    void shedLockConfigProvidesRedisAndFallbackLockProviders() {
        var config = new OrderShedLockConfig();
        LockProvider fallback = config.fallbackNoOpLockProvider();
        var lockConfig = new LockConfiguration(Instant.now(), "order_reminder_dispatch",
                Duration.ofMinutes(4), Duration.ofSeconds(30));
        assertThat(fallback.lock(lockConfig)).isPresent();

        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        LockProvider redisProvider = config.redisLockProvider(connectionFactory);
        assertThat(redisProvider).isInstanceOf(RedisLockProvider.class);
    }
}
