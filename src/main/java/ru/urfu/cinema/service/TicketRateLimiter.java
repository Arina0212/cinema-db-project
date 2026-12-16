package ru.urfu.cinema.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import ru.urfu.cinema.web.error.RateLimitExceededException;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class TicketRateLimiter {

    public static final String KEY_PREFIX = "cinema:rate:tickets:";
    private static final long LIMIT = 3;
    private static final Duration WINDOW = Duration.ofSeconds(60);

    private final StringRedisTemplate stringRedisTemplate;

    public void check(Long visitorId) {
        String key = KEY_PREFIX + visitorId;

        stringRedisTemplate.opsForValue().setIfAbsent(key, "0", WINDOW);
        Long count = stringRedisTemplate.opsForValue().increment(key);

        if (count != null && count > LIMIT) {
            Long ttlSeconds = stringRedisTemplate.getExpire(key, TimeUnit.SECONDS);
            long wait = ttlSeconds == null || ttlSeconds < 1 ? 1 : ttlSeconds;
            throw new RateLimitExceededException(
                    "Не больше " + LIMIT + " билетов в минуту на посетителя. Повторите через " + wait + " с.");
        }

        Long ttlSeconds = stringRedisTemplate.getExpire(key, TimeUnit.SECONDS);
        if (ttlSeconds != null && ttlSeconds < 0) {
            stringRedisTemplate.expire(key, WINDOW);
        }
    }
}
