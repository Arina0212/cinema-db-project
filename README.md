# Кинотеатр — ДЗ 1 и ДЗ 2 (PostgreSQL + Redis)

Spring Boot 3.5, Hibernate, PostgreSQL и Redis. Вариант 3 «Кинотеатр», Арина Шубина.

## Модель данных (ДЗ 1)

Пять сущностей и три типа связей.

| Таблица | Сущность | Поля |
|---|---|---|
| `film` | `Film` | `id`, `title` (unique), `genre`, `duration_minutes` |
| `movie_session` | `Session` | `id`, `film_id` → `film`, `starts_at`, `hall`, `price` |
| `visitor` | `Visitor` | `id`, `full_name`, `email` (unique) |
| `bonus_card` | `BonusCard` | `id`, `card_number` (unique), `bonus_points`, `issued_at`, `visitor_id` (unique) → `visitor` |
| `ticket` | `Ticket` | `id`, `visitor_id` → `visitor`, `session_id` → `session`, `seat_number`, `price`, `purchased_at` |

Связь «один-ко-многим» между фильмом и сеансом держится на `Session.film` (`@ManyToOne` + `@JoinColumn(name = "film_id")`), обратная сторона в `Film.sessions` (`@OneToMany(mappedBy = "film")`).

Связь «многие-ко-многим» между посетителем и сеансом идёт через связующую сущность `Ticket`: две `@ManyToOne` и собственные атрибуты (место, цена, время покупки).

Связь «один-к-одному» между посетителем и бонусной картой: внешний ключ `visitor_id` с ограничением уникальности лежит в `bonus_card`, у `Visitor` обратная сторона `mappedBy = "visitor"`.

У билета есть уникальный составной ключ `(session_id, seat_number)`: на одно место
на один сеанс продаётся ровно один билет.

## Запуск

Нужны Docker и JDK 17+. Поднимаем PostgreSQL и Redis одной командой:

```bash
docker compose up -d
```

В `docker-compose.yml` два сервиса:

- `postgres` — `postgres:17-alpine`, порт хоста 5433 (внутри 5432);
- `redis` — `redis:8.12`, порт хоста 6380 (внутри 6379), healthcheck `redis-cli ping`.

Порты 5433 и 6380 выбраны, чтобы не конфликтовать с локальными PostgreSQL и Redis на 5432 и 6379. Приложение по умолчанию подключается именно к 5433 и 6380.

Затем запускаем приложение:

```bash
mvn spring-boot:run
```

Приложение поднимется на `http://localhost:8080`. При первом запуске `DataInitializer` заливает демонстрационные данные: 4 фильма, 5 сеансов, 3 посетителя с бонусными картами и 5 билетов. При повторном запуске данные не дублируются.

Если использовать локальные PostgreSQL и Redis (без Docker), переменные задаются в PowerShell:

```powershell
$env:DB_URL="jdbc:postgresql://localhost:5432/cinema"
$env:DB_USERNAME="cinema"
$env:DB_PASSWORD="cinema"
$env:REDIS_HOST="localhost"
$env:REDIS_PORT="6379"
mvn spring-boot:run
```

Та же комбинация уже прописана в конфигурации запуска IntelliJ `CinemaApplication (local PG)` (`.run/CinemaApplication (local PG).run.xml`): локальная база на 5432 и локальный Redis на 6379.

Все HTTP-запросы продублированы в `http/requests.http`, файл открывается в IntelliJ IDEA.


## ДЗ 2: Redis

### 1. Подключение

В `pom.xml` добавлены `spring-boot-starter-data-redis` (Lettuce) и `spring-boot-starter-cache`.

В `src/main/resources/application.yml`:

```yaml
spring:
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6380}
```

`RedisCacheConfig` включает кэширование (`@EnableCaching`), настраивает менеджер кэша на 60 секунд, префикс ключей `cinema:cache:` и JSON-сериализацию DTO `FilmDto`.

### 2. Кэш карточки фильма

`FilmService.findById` помечен `@Cacheable(cacheNames = "filmCard", key = "#id")`: первый вызов читает фильм из PostgreSQL, дальнейшие 60 секунд отдают DTO из Redis. В кэш попадает `FilmDto`, не сущность.

`FilmService.update` помечен `@CacheEvict(cacheNames = "filmCard", key = "#id")`: после изменения фильма запись удаляется, следующее чтение снова идёт в базу.

Проверка:

```bash
curl "http://localhost:8080/api/films/1"
curl "http://localhost:8080/api/films/1"
```

В логе первый вызов сопровождается `select ... from film f1_0 where f1_0.id=?`, второй вызова SQL не даёт (в логе новых строк нет). Ключ и TTL в Redis:

```bash
docker compose exec redis redis-cli KEYS "cinema:cache:filmCard::*"
docker compose exec redis redis-cli TTL "cinema:cache:filmCard::1"
docker compose exec redis redis-cli GET "cinema:cache:filmCard::1"
```

Вывод `redis-cli` при проверке:

```text
$ docker compose exec redis redis-cli KEYS "cinema:cache:filmCard::*"
1) "cinema:cache:filmCard::1"

$ docker compose exec redis redis-cli TTL "cinema:cache:filmCard::1"
(integer) 58

$ docker compose exec redis redis-cli GET "cinema:cache:filmCard::1"
"{\"id\":1,\"title\":\"Интерстеллар\",\"genre\":\"фантастика\",\"durationMinutes\":169}"
```

Изменение фильма и сброс кэша:

```bash
curl -X PUT "http://localhost:8080/api/films/1" \
  -H "Content-Type: application/json" \
  -d '{"title":"Интерстеллар (4K)","genre":"фантастика","durationMinutes":170}'
```

После `PUT` ключа `cinema:cache:filmCard::1` в Redis нет, а следующий `GET /api/films/1` снова даёт `SELECT` в логе и уже возвращает обновлённое название. В логе проверки это выглядело так:

```
GET /api/films/1
Hibernate:
    select f1_0.id, f1_0.duration_minutes, f1_0.genre, f1_0.title
    from film f1_0 where f1_0.id=?

GET /api/films/1
(новых строк SQL в логе нет)

PUT /api/films/1
Hibernate:
    update film set duration_minutes=?, genre=?, title=? where id=?

GET /api/films/1
Hibernate:
    select f1_0.id, f1_0.duration_minutes, f1_0.genre, f1_0.title
    from film f1_0 where f1_0.id=?
```

### 3. Лимит билетов в минуту

`TicketRateLimiter.check` через `StringRedisTemplate` выставляет ключ `cinema:rate:tickets:<visitorId>` командой `SET ... NX EX 60`, затем делает `INCR`. Разрешено не больше 3 покупок в минуту на посетителя. На четвёртой попытке выбрасывается `RateLimitExceededException`, `GlobalExceptionHandler` возвращает HTTP 429 с `ProblemDetail`:

```json
{"type":"about:blank","title":"Too Many Requests","status":429,"detail":"Не больше 3 билетов в минуту на посетителя. Повторите через 59 с.","instance":"/api/tickets"}
```

Лимит проверяет `TicketService.buy`.

Проверка (4 разных места для посетителя 3):

```bash
for seat in 20 21 22 23; do
  curl -i -X POST "http://localhost:8080/api/tickets" \
    -H "Content-Type: application/json" \
    -d "{\"visitorId\":3,\"sessionId\":1,\"seatNumber\":$seat}"
done
```

Первые три запроса вернут `201 Created`, четвёртый — `429 Too Many Requests`. Значение и TTL ключа:

```bash
docker compose exec redis redis-cli GET "cinema:rate:tickets:3"
docker compose exec redis redis-cli TTL "cinema:rate:tickets:3"
```

```text
$ docker compose exec redis redis-cli GET "cinema:rate:tickets:3"
"4"

$ docker compose exec redis redis-cli TTL "cinema:rate:tickets:3"
(integer) 59
```

### 4. Рейтинг фильмов по выручке

Показатель — сумма цен билетов фильма (билеты связаны с сеансами, сеансы с фильмом). JPQL-запрос `TicketRepository.sumRevenueByFilm` считает выручку по `film_id`.

`FilmRatingService` хранит рейтинг в Redis Sorted Set `cinema:rating:films:revenue`: элемент — `id` фильма, балл — выручка. Названия фильмов в Redis не хранятся, они догружаются из PostgreSQL по `id`.

- При старте `ApplicationReadyEvent` вызывает `FilmRatingService.rebuildFromDatabase`: ключ очищается и заново заполняется всеми фильмами по данным из PostgreSQL.
- При покупке билета `TicketService.purchase` регистрирует `afterCommit`-синхронизацию, которая вызывает `FilmRatingService.addRevenue` с `ZINCRBY` на цену билета.
- Если ключ рейтинга отсутствует при чтении, `ensureRatingExists` пересобирает его из PostgreSQL.
- `top(limit)` делает `ZREVRANGE ... WITHSCORES` и догружает названия из PostgreSQL.
- `rank(id)` делает `ZREVRANK` и возвращает место (нумерация с 1).

Проверка:

```bash
curl "http://localhost:8080/api/films/top-revenue?limit=5"
curl "http://localhost:8080/api/films/1/rank"
docker compose exec redis redis-cli ZREVRANGE "cinema:rating:films:revenue" 0 -1 WITHSCORES
```

```text
$ docker compose exec redis redis-cli ZREVRANGE "cinema:rating:films:revenue" 0 -1 WITHSCORES
1) "1"
2) "855"
3) "2"
4) "520"
5) "3"
6) "360"
7) "4"
8) "350"
```

Пример ответа `top-revenue`:

```json
[
  {"rank":1,"filmId":1,"title":"Интерстеллар","revenue":855.00},
  {"rank":2,"filmId":2,"title":"Дюна: Часть вторая","revenue":520.00},
  {"rank":3,"filmId":3,"title":"Оппенгеймер","revenue":360.00},
  {"rank":4,"filmId":4,"title":"Барби","revenue":350.00}
]
```

Проверка восстановления после очистки Redis:

```bash
docker compose exec redis redis-cli DEL "cinema:rating:films:revenue"
curl "http://localhost:8080/api/films/top-revenue?limit=5"
docker compose exec redis redis-cli ZREVRANGE "cinema:rating:films:revenue" 0 -1 WITHSCORES
```

После `DEL` первый же `top-revenue` пересобирает рейтинг из PostgreSQL, и ответ снова содержит те же фильмы и выручку. В логе появляется строка `Рейтинг фильмов по выручке пересобран в Redis: фильмов 4, ключ cinema:rating:films:revenue`.


### Сценарии ДЗ 1

Покупка билета:

```bash
curl "http://localhost:8080/api/sessions?filmId=1"
curl -X POST "http://localhost:8080/api/tickets" \
  -H "Content-Type: application/json" \
  -d '{"visitorId":1,"sessionId":1,"seatNumber":10}'
```

Повтор на то же место вернёт `409 Conflict`, на несуществующего посетителя `404 Not Found`. У Арины Шубиной на карте больше 100 баллов, поэтому срабатывает скидка 10 % и начисляются новые баллы.

Динамический поиск через Criteria API:

```bash
curl "http://localhost:8080/api/sessions/search?hall=%D0%97%D0%B0%D0%BB%201&maxPrice=430"
```

JPQL с `join fetch`:

```bash
curl "http://localhost:8080/api/sessions/schedule?from=2026-11-24T00:00:00&to=2026-12-31T23:59:59"
```

Нативный SQL:

```bash
curl "http://localhost:8080/api/tickets/sold?sessionId=1"
curl "http://localhost:8080/api/bonus-cards/total-points"
```

Регистрация посетителя с бонусной картой:

```bash
curl -X POST "http://localhost:8080/api/visitors" \
  -H "Content-Type: application/json" \
  -d '{"fullName":"Пётр Сидоров","email":"petr.sidorov@example.com"}'
```