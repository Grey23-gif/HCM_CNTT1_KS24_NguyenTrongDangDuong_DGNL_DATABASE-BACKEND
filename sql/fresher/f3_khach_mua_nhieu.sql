-- F3. Khách mua nhiều vé (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
SELECT c.full_name, c.email, SUM(t.quantity) AS tong_ve
FROM customers c
INNER JOIN tickets t ON t.customer_id = c.id 
WHERE t.status = 'CONFIRMED'

GROUP BY c.id, c.full_name, c.email
HAVING SUM(t.quantity) >= 6

ORDER BY tong_ve DESC, c.full_name ASC;