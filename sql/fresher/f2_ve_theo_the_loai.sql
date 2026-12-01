-- F2. Số phim và số vé theo thể loại (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
SELECT m.genre
COUNT (DISTINCT m.id) AS so_phim,
COALESCE(
    SUM(
        CASE WHEN t.status = 'CONFIRMED'
             THEN t.quantity
             ELSE 0
        END
        ), 0) AS so_ve

FROM movies m
LEFT JOIN tickets t ON t.movie_id = m.id AND t.status = 'CONFIRMED'

GROUP BY m.genre
ORDER BY so_phim DESC, m.genre ASC;