package demo;

import java.util.List;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class SelectionApplication {
    private static final Map<String, List<String>> FIELDS = Map.of(
        "colleges", List.of("code", "name"),
        "majors", List.of("code", "name", "college_id"),
        "teachers", List.of("code", "name", "college_id"),
        "students", List.of("code", "name", "major_id"),
        "courses", List.of("code", "name", "teacher_id", "capacity", "schedule"),
        "enrollments", List.of("student_id", "course_id"),
        "notices", List.of("title", "content")
    );
    private final JdbcTemplate db;

    public SelectionApplication(JdbcTemplate db) {
        this.db = db;
    }

    public static void main(String[] args) {
        SpringApplication.run(SelectionApplication.class, args);
    }

    @GetMapping("/{table}")
    List<Map<String, Object>> list(@PathVariable String table) {
        fields(table);
        return db.queryForList("SELECT * FROM " + table + " ORDER BY id DESC");
    }

    @PostMapping("/{table}")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public void create(@PathVariable String table, @RequestBody Map<String, Object> payload) {
        var columns = fields(table);
        var values = values(columns, payload);
        if (table.equals("enrollments")) {
            long student = (Long) values[0];
            long course = (Long) values[1];
            var students = db.queryForList("SELECT id FROM students WHERE id=? FOR UPDATE", student);
            if (students.isEmpty()) throw error(HttpStatus.NOT_FOUND, "学生不存在");
            var courses = db.queryForList("SELECT capacity, schedule FROM courses WHERE id=? FOR UPDATE", course);
            if (courses.isEmpty()) throw error(HttpStatus.NOT_FOUND, "课程不存在");
            if (count("SELECT COUNT(*) FROM enrollments WHERE student_id=? AND course_id=?", student, course) > 0) {
                throw error(HttpStatus.CONFLICT, "该学生已选此课程");
            }
            if (count("SELECT COUNT(*) FROM enrollments WHERE course_id=?", course)
                    >= ((Number) courses.get(0).get("capacity")).longValue()) {
                throw error(HttpStatus.CONFLICT, "课程名额已满");
            }
            if (count("SELECT COUNT(*) FROM enrollments e JOIN courses c ON e.course_id=c.id WHERE e.student_id=? AND c.schedule=?",
                    student, courses.get(0).get("schedule")) > 0) {
                throw error(HttpStatus.CONFLICT, "该学生已选相同时段的课程");
            }
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(columns.size(), "?"));
        db.update("INSERT INTO " + table + " (" + String.join(",", columns) + ") VALUES (" + placeholders + ")", values);
    }

    @PutMapping("/{table}/{id}")
    @Transactional
    public void update(@PathVariable String table, @PathVariable long id, @RequestBody Map<String, Object> payload) {
        var columns = fields(table);
        if (table.equals("enrollments")) throw error(HttpStatus.METHOD_NOT_ALLOWED, "请退选后重新选课");
        var args = java.util.Arrays.copyOf(values(columns, payload), columns.size() + 1);
        args[columns.size()] = id;
        if (table.equals("courses")) {
            var existing = db.queryForList("SELECT schedule FROM courses WHERE id=? FOR UPDATE", id);
            if (existing.isEmpty()) throw error(HttpStatus.NOT_FOUND, "记录不存在");
            long enrolled = count("SELECT COUNT(*) FROM enrollments WHERE course_id=?", id);
            if ((Long) args[3] < enrolled) throw error(HttpStatus.CONFLICT, "容量不能低于已选人数");
            if (enrolled > 0 && !existing.get(0).get("schedule").equals(args[4])) {
                throw error(HttpStatus.CONFLICT, "已有选课记录，不能修改时段");
            }
        }
        String assignments = String.join(",", columns.stream().map(column -> column + "=?").toList());
        requireAffected(db.update("UPDATE " + table + " SET " + assignments + " WHERE id=?", args));
    }

    @DeleteMapping("/{table}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String table, @PathVariable long id) {
        fields(table);
        requireAffected(db.update("DELETE FROM " + table + " WHERE id=?", id));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflictingData() {
        return Map.of("error", "编号重复、关联记录不存在，或该记录仍被其他数据引用");
    }

    @ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ResponseEntity<Map<String, String>> responseError(ResponseStatusException failure) {
        return org.springframework.http.ResponseEntity.status(failure.getStatusCode())
            .body(Map.of("error", failure.getReason()));
    }

    private List<String> fields(String table) {
        var result = FIELDS.get(table);
        if (result == null) throw error(HttpStatus.NOT_FOUND, "模块不存在");
        return result;
    }

    private Object[] values(List<String> columns, Map<String, Object> payload) {
        return columns.stream().map(column -> {
            String value = String.valueOf(payload.getOrDefault(column, "")).strip();
            if (column.endsWith("_id") || column.equals("capacity")) {
                try {
                    long number = Long.parseLong(value);
                    if (number > 0 && (!column.equals("capacity") || number <= Integer.MAX_VALUE)) return number;
                } catch (NumberFormatException ignored) {
                    // Invalid input is returned as a normal validation error below.
                }
                throw error(HttpStatus.BAD_REQUEST, column + " 须为有效正整数");
            }
            int limit = column.equals("content") ? 2000 : column.equals("code") ? 40 : 100;
            if (payload.get(column) instanceof String && !value.isEmpty() && value.length() <= limit) return value;
            throw error(HttpStatus.BAD_REQUEST, column + " 长度应在 1 到 " + limit + " 之间");
        }).toArray();
    }

    private long count(String sql, Object... args) {
        return db.queryForObject(sql, Long.class, args);
    }

    private void requireAffected(int count) {
        if (count == 0) throw error(HttpStatus.NOT_FOUND, "记录不存在");
    }

    private ResponseStatusException error(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }
}
