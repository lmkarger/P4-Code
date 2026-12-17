package edu.icu.data;

import edu.icu.model.Student;
import edu.icu.model.Submission;

import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class DatabaseManager {
    private final String dbUrl;

    public DatabaseManager(String dbFilePath) {
        this.dbUrl = "jdbc:sqlite:" + dbFilePath;
        initDatabase();
    }

    private void initDatabase() {
        String createStudentsTable = """
            CREATE TABLE IF NOT EXISTS students (
                student_id TEXT PRIMARY KEY,
                first_name TEXT NOT NULL,
                last_name TEXT NOT NULL,
                email TEXT NOT NULL,
                section TEXT NOT NULL,
                ref_image_path TEXT
            );
            """;

        String createSubmissionsTable = """
            CREATE TABLE IF NOT EXISTS submissions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                student_id TEXT NOT NULL,
                status TEXT NOT NULL,
                match_score REAL NOT NULL,
                override_reason TEXT,
                live_image_path TEXT,
                timestamp TEXT NOT NULL,
                FOREIGN KEY (student_id) REFERENCES students(student_id)
            );
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             Statement stmt = conn.createStatement()) {
            stmt.execute(createStudentsTable);
            stmt.execute(createSubmissionsTable);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to initialize SQLite database: " + e.getMessage(), e);
        }
    }

    public void upsertStudent(Student student) {
        String sql = """
            INSERT INTO students (student_id, first_name, last_name, email, section, ref_image_path)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(student_id) DO UPDATE SET
                first_name = excluded.first_name,
                last_name = excluded.last_name,
                email = excluded.email,
                section = excluded.section,
                ref_image_path = excluded.ref_image_path;
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, student.getStudentId());
            pstmt.setString(2, student.getFirstName());
            pstmt.setString(3, student.getLastName());
            pstmt.setString(4, student.getEmail());
            pstmt.setString(5, student.getSection());
            pstmt.setString(6, student.getRefImagePath());
            pstmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Error saving student record: " + e.getMessage(), e);
        }
    }

    /**
     * Universal Single-Attribute Lookup: matches Student ID, First Name, Last Name, or Email.
     */
    public List<Student> findStudentsByIdentifier(String query) {
        List<Student> results = new ArrayList<>();
        String trimmed = (query == null) ? "" : query.trim();

        String sql = """
            SELECT student_id, first_name, last_name, email, section, ref_image_path
            FROM students
            WHERE LOWER(student_id) = LOWER(?)
               OR LOWER(first_name) = LOWER(?)
               OR LOWER(last_name) = LOWER(?)
               OR LOWER(email) = LOWER(?);
            """; //FIXED MULTI-CANDIDATE LOOKUP ISSUE (THERE SHOULD BE NO LIMIT 1)

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, trimmed);
            pstmt.setString(2, trimmed);
            pstmt.setString(3, trimmed);
            pstmt.setString(4, trimmed);

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    results.add(new Student(
                            rs.getString("student_id"),
                            rs.getString("first_name"),
                            rs.getString("last_name"),
                            rs.getString("email"),
                            rs.getString("section"),
                            rs.getString("ref_image_path")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error querying student records: " + e.getMessage(), e);
        }

        // if (results.isEmpty()) {
        //     results.add(new Student("0000", "Default", "Student", "unassigned@university.edu", "GEN-000", ""));
        // } 
        // FIXED INVALID/EMPTY LOOKUP INPUT ISSUE
        return results;
    }

    public int logSubmission(String studentId, String status, double matchScore,
                             String overrideReason, String liveImagePath) {
        String sql = """
            INSERT INTO submissions (student_id, status, match_score, override_reason, live_image_path, timestamp)
            VALUES (?, ?, ?, ?, ?, ?);
            """;
        String now = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, studentId);
            pstmt.setString(2, status);
            pstmt.setDouble(3, matchScore);
            pstmt.setString(4, overrideReason);
            pstmt.setString(5, liveImagePath);
            pstmt.setString(6, now);
            pstmt.executeUpdate();

            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getInt(1);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error logging submission: " + e.getMessage(), e);
        }
        return -1;
    }

    public boolean hasSubmission(String studentId) {
        String sql = "SELECT 1 FROM submissions WHERE student_id = ? LIMIT 1;";

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, studentId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error checking existing submissions: " + e.getMessage(), e);
        }
    }

    public void flagAllSubmissions(String studentId, String note) {
        String sql = """
            UPDATE submissions
            SET status = 'FLAGGED',
                override_reason = CASE
                    WHEN override_reason IS NULL OR override_reason = '' THEN ?
                    WHEN INSTR(override_reason, ?) > 0 THEN override_reason
                    ELSE override_reason || '; ' || ?
                END
            WHERE student_id = ?;
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, note);
            pstmt.setString(2, note);
            pstmt.setString(3, note);
            pstmt.setString(4, studentId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Error flagging submissions: " + e.getMessage(), e);
        }
    }

    public String getReferenceImagePath(String studentId) {
        String sql = "SELECT ref_image_path FROM students WHERE student_id = ?;";

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, studentId);
            try (ResultSet rs = pstmt.executeQuery()) {
                String path = rs.next() ? rs.getString("ref_image_path") : null;
                return path == null ? "" : path;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error fetching reference photo: " + e.getMessage(), e);
        }
    }

    public List<Submission> getAllSubmissions() {
        List<Submission> list = new ArrayList<>();
        String sql = "SELECT id, student_id, status, match_score, override_reason, live_image_path, timestamp FROM submissions ORDER BY id ASC;";

        try (Connection conn = DriverManager.getConnection(dbUrl);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                list.add(new Submission(
                        rs.getInt("id"),
                        rs.getString("student_id"),
                        rs.getString("status"),
                        rs.getDouble("match_score"),
                        rs.getString("override_reason"),
                        rs.getString("live_image_path"),
                        rs.getString("timestamp")
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error fetching submissions: " + e.getMessage(), e);
        }
        return list;
    }

    public List<Submission> getFlaggedOrOverriddenSubmissions() {
        List<Submission> list = new ArrayList<>();
        String sql = """
            SELECT id, student_id, status, match_score, override_reason, live_image_path, timestamp
            FROM submissions
            WHERE status IN ('FLAGGED', 'ACCEPTED_WITH_OVERRIDE')
            ORDER BY id ASC;
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                list.add(new Submission(
                        rs.getInt("id"),
                        rs.getString("student_id"),
                        rs.getString("status"),
                        rs.getDouble("match_score"),
                        rs.getString("override_reason"),
                        rs.getString("live_image_path"),
                        rs.getString("timestamp")
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error fetching flagged submissions: " + e.getMessage(), e);
        }
        return list;
    }
}
