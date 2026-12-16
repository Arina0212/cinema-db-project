package ru.urfu.cinema.web.dto;

import java.math.BigDecimal;

public record FilmRankingDto(long rank, Long filmId, String title, BigDecimal revenue) {
}
