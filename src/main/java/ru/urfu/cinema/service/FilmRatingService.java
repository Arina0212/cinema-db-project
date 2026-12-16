package ru.urfu.cinema.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import ru.urfu.cinema.domain.Film;
import ru.urfu.cinema.repository.FilmRepository;
import ru.urfu.cinema.repository.FilmRevenue;
import ru.urfu.cinema.repository.TicketRepository;
import ru.urfu.cinema.web.dto.FilmRankingDto;
import ru.urfu.cinema.web.error.NotFoundException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class FilmRatingService {

    private static final Logger log = LoggerFactory.getLogger(FilmRatingService.class);

    public static final String FILM_REVENUE_KEY = "cinema:rating:films:revenue";

    private final StringRedisTemplate stringRedisTemplate;
    private final FilmRepository filmRepository;
    private final TicketRepository ticketRepository;

    @EventListener(ApplicationReadyEvent.class)
    public void rebuildOnStartup() {
        rebuildFromDatabase();
    }

    public synchronized void rebuildFromDatabase() {
        Map<Long, BigDecimal> revenues = new HashMap<>();
        for (FilmRevenue row : ticketRepository.sumRevenueByFilm()) {
            revenues.put(row.getFilmId(), row.getRevenue() == null ? BigDecimal.ZERO : row.getRevenue());
        }

        stringRedisTemplate.delete(FILM_REVENUE_KEY);
        List<Film> films = filmRepository.findAll();
        for (Film film : films) {
            BigDecimal revenue = revenues.getOrDefault(film.getId(), BigDecimal.ZERO);
            stringRedisTemplate.opsForZSet().add(FILM_REVENUE_KEY, film.getId().toString(), revenue.doubleValue());
        }

        log.info("Рейтинг фильмов по выручке пересобран в Redis: фильмов {}, ключ {}",
                films.size(), FILM_REVENUE_KEY);
    }

    public void addRevenue(Long filmId, BigDecimal amount) {
        if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(FILM_REVENUE_KEY))) {
            rebuildFromDatabase();
            return;
        }
        stringRedisTemplate.opsForZSet().incrementScore(FILM_REVENUE_KEY, filmId.toString(), amount.doubleValue());
    }

    public List<FilmRankingDto> top(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit должен быть положительным");
        }
        ensureRatingExists();
        Set<ZSetOperations.TypedTuple<String>> tuples =
                stringRedisTemplate.opsForZSet().reverseRangeWithScores(FILM_REVENUE_KEY, 0, limit - 1);
        if (tuples == null || tuples.isEmpty()) {
            return List.of();
        }

        List<Long> ids = tuples.stream()
                .map(ZSetOperations.TypedTuple::getValue)
                .map(Long::valueOf)
                .toList();
        Map<Long, Film> films = new LinkedHashMap<>();
        filmRepository.findAllById(ids).forEach(film -> films.put(film.getId(), film));

        List<FilmRankingDto> result = new ArrayList<>();
        long position = 1;
        for (ZSetOperations.TypedTuple<String> tuple : tuples) {
            Long filmId = Long.valueOf(tuple.getValue());
            Film film = films.get(filmId);
            if (film == null) {
                continue;
            }
            result.add(new FilmRankingDto(position++, filmId, film.getTitle(), toMoney(tuple.getScore())));
        }
        return result;
    }

    public FilmRankingDto rank(Long filmId) {
        Film film = filmRepository.findById(filmId)
                .orElseThrow(() -> new NotFoundException("Фильм " + filmId + " не найден"));
        ensureRatingExists();

        String member = filmId.toString();
        if (stringRedisTemplate.opsForZSet().score(FILM_REVENUE_KEY, member) == null) {
            stringRedisTemplate.opsForZSet().add(FILM_REVENUE_KEY, member, 0.0);
        }

        Long reverseRank = stringRedisTemplate.opsForZSet().reverseRank(FILM_REVENUE_KEY, member);
        Double score = stringRedisTemplate.opsForZSet().score(FILM_REVENUE_KEY, member);
        long position = reverseRank == null ? 0 : reverseRank + 1;
        return new FilmRankingDto(position, filmId, film.getTitle(), toMoney(score));
    }

    private void ensureRatingExists() {
        if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(FILM_REVENUE_KEY))) {
            rebuildFromDatabase();
        }
    }

    private BigDecimal toMoney(Double score) {
        double value = score == null ? 0.0 : score;
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
