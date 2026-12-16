package ru.urfu.cinema.repository;

import java.math.BigDecimal;

public interface FilmRevenue {
    Long getFilmId();

    BigDecimal getRevenue();
}
