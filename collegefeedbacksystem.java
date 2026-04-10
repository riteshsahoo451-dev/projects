import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * CollegeFeedbackWeb.java
 * Single-file small feedback system:
 * - Admin: view all feedback, add/remove faculty & students
 * - Faculty: view all feedback and reply
 * - Student: submit feedback and view own feedback + reply
 *
 * Added features:
 *  - Save feedback to CSV file automatically (feedback.csv)
 *  - Student search option for admin
 *  - Feedback analytics page for admin with inline SVG bar chart
 *  - Login time tracking (last login shown in topbar)
 *  - Dark mode toggle (persisted in localStorage)
 *
 * Original behavior preserved.
 */
public class CollegeFeedbackWeb {

    // in-memory data
    private static final Map<String, String> users = new HashMap<>();        // id -> password
    private static final Map<String, String> userRoles = new HashMap<>();    // id -> role ("admin","faculty","student")
    private static final List<Map<String, String>> responses = new ArrayList<>(); // feedback entries

    // new: track last login times (id -> ISO time string)
    private static final Map<String, String> lastLoginTime = new HashMap<>();

    // file where we persist feedback automatically (CSV)
    private static final String FEEDBACK_CSV = "feedback.csv";

    public static void main(String[] args) throws Exception {
        // seed users
        users.put("admin", "admin123"); userRoles.put("admin", "admin");
        users.put("faculty", "fac1");       userRoles.put("faculty", "faculty");
        users.put("student", "stud1");      userRoles.put("student", "student");

        // ensure CSV file exists with header
        ensureCsvHeader();

        HttpServer server = HttpServer.create(new InetSocketAddress(8000), 0);
        server.createContext("/", new LoginHandler());
        server.createContext("/dashboard", new DashboardHandler());
        server.createContext("/feedback", new FeedbackHandler());
        server.createContext("/facultyReplies", new FacultyReplyHandler());
        server.createContext("/studentReplies", new StudentRepliesHandler());
        server.createContext("/adminUsers", new AdminUsersHandler());

        // added contexts
        server.createContext("/analytics", new AnalyticsHandler());
        server.createContext("/export", new ExportHandler());
        server.createContext("/searchStudent", new SearchStudentHandler());

        server.setExecutor(null);
        System.out.println("🚀 Server started at http://localhost:8000/");
        server.start();
    }

    // ----------------- HELPERS -----------------
    private static void send(HttpExchange ex, String html) throws IOException {
        byte[] resp = html.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
        ex.sendResponseHeaders(200, resp.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
    }

    private static void redirect(HttpExchange ex, String location) throws IOException {
        ex.getResponseHeaders().add("Location", location);
        ex.sendResponseHeaders(302, -1);
        ex.close();
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String,String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) map.put(kv[0], kv[1]);
        }
        return map;
    }

    private static Map<String, String> parseForm(String body) {
        Map<String,String> map = new HashMap<>();
        if (body == null || body.isEmpty()) return map;
        for (String pair : body.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) {
                String key = kv[0];
                String val = kv[1];
                try {
                    val = URLDecoder.decode(val, StandardCharsets.UTF_8.name());
                } catch (UnsupportedEncodingException e) { /* won't happen */ }
                map.put(key, val);
            }
        }
        return map;
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");
    }

    // ----------------- LOGIN -----------------
    static class LoginHandler implements HttpHandler {
        @Override public void handle(HttpExchange exchange) throws IOException {
            if ("POST".equals(exchange.getRequestMethod())) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String,String> form = parseForm(body);
                String id = form.get("id");
                String pass = form.get("password");

                if (id != null && users.containsKey(id) && users.get(id).equals(pass)) {
                    String role = userRoles.getOrDefault(id, "student");
                    // record login time
                    String now = DateTimeFormatter.ISO_INSTANT.format(Instant.now());
                    lastLoginTime.put(id, now);
                    // redirect to dashboard with role/id
                    redirect(exchange, "/dashboard?role=" + role + "&id=" + id);
                } else {
                    String html = simplePage("Login - Failed",
                        "<h3 style='color:#c82333;'>❌ Invalid ID or Password</h3>" +
                        "<a class='btn' href='/'>Try Again</a>");
                    send(exchange, html);
                }
            } else {
                // show login page
                StringBuilder sb = new StringBuilder();
                sb.append("<html><head><title>Login</title>");
                sb.append(commonStyles());
                sb.append(commonDarkModeScript());
                sb.append("</head><body>");
                sb.append(centerBoxStart("🔐 Login"));
                sb.append("<form method='POST'>");
                sb.append("<input name='id' placeholder='User ID' required><br>");
                sb.append("<input name='password' type='password' placeholder='Password' required><br>");
                sb.append("<button class='btn' type='submit'>Login</button>");
                sb.append("</form>");
                sb.append("<p style='font-size:12px;color:#444;margin-top:8px;'>Default accounts: admin/admin123, faculty/fac1, student/stud1</p>");
                sb.append(centerBoxEnd());
                sb.append("</body></html>");
                send(exchange, sb.toString());
            }
        }
    }

    // ----------------- DASHBOARD -----------------
    static class DashboardHandler implements HttpHandler {
        @Override public void handle(HttpExchange exchange) throws IOException {
            Map<String,String> q = parseQuery(exchange.getRequestURI().getQuery());
            String role = q.get("role");
            String id = q.get("id");

            if (role == null || id == null) {
                redirect(exchange, "/");
                return;
            }

            StringBuilder sb = new StringBuilder();
            sb.append("<html><head><title>Dashboard</title>");
            sb.append(commonStyles());
            sb.append(commonDarkModeScript());
            sb.append("</head><body>");
            // include last login time in topBar
            String lastLogin = lastLoginTime.get(id);
            String userTitle = id;
            if (lastLogin != null) {
                // format to readable local time
                try {
                    Instant in = Instant.parse(lastLogin);
                    String fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                                    .withZone(ZoneId.systemDefault()).format(in);
                    userTitle = id + " (Last login: " + fmt + ")";
                } catch (Exception ignored) { /* leave as raw ISO */ }
            }
            sb.append(topBar("Dashboard", userTitle, role));

            sb.append("<div class='container'>");
            sb.append("<h2>Welcome, ").append(escapeHtml(id)).append(" — <small>").append(escapeHtml(role)).append("</small></h2>");

            if ("admin".equals(role)) {
                sb.append("<div class='grid'>");
                sb.append(cardLink("/adminUsers?id=admin", "Manage Users", "➕/🗑 Add or remove faculty & students"));
                sb.append(cardLink("/studentReplies?id=admin", "View All Feedback", "📊 Read-only table of all feedback"));
                sb.append(cardLink("/analytics?id=admin", "Analytics", "📈 Feedback summary & chart"));
                sb.append(cardLink("/export?id=admin", "Export CSV", "💾 Download feedback.csv"));
                sb.append("</div>");
            } else if ("faculty".equals(role)) {
                sb.append("<div class='grid'>");
                sb.append(cardLink("/facultyReplies?id=" + id, "Reply to Feedback", "✍ View & reply to student feedback"));
                sb.append(cardLink("/studentReplies?id=admin", "View All Feedback (read-only)", "📋 Read-only table"));
                sb.append("</div>");
            } else { // student
                sb.append("<div class='grid'>");
                sb.append(cardLink("/feedback?id=" + id, "Submit Feedback", "📝 Fill the survey"));
                sb.append(cardLink("/studentReplies?id=" + id, "My Feedback & Replies", "📩 View submissions and replies"));
                sb.append("</div>");
            }

            sb.append("<div style='text-align:center;margin-top:18px;'><a class='btn' href='/'>🔒 Logout</a></div>");
            sb.append("<div style='text-align:center;margin-top:8px;'><button class='btn' onclick='toggleDarkMode()'>Toggle Dark Mode</button></div>");

            sb.append("</div></body></html>");
            send(exchange, sb.toString());
        }
    }

    // ----------------- FEEDBACK (Student) -----------------
    static class FeedbackHandler implements HttpHandler {
        @Override public void handle(HttpExchange exchange) throws IOException {
            Map<String,String> q = parseQuery(exchange.getRequestURI().getQuery());
            String studentId = q.get("id");
            if (studentId == null) { redirect(exchange, "/"); return; }

            if ("POST".equals(exchange.getRequestMethod())) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String,String> form = parseForm(body);
                // ensure studentId stored
                form.put("studentId", studentId);
                // default reply empty
                form.putIfAbsent("reply", "");
                synchronized (responses) {
                    responses.add(form);
                }
                // new: save to CSV immediately
                try {
                    appendFeedbackToCsv(form);
                } catch (Exception e) {
                    System.err.println("Failed to append feedback to CSV: " + e.getMessage());
                }

                String html = simplePage("Submitted",
                    "<h3 style='color:green;'>✅ Feedback Submitted</h3>" +
                    "<a class='btn' href='/studentReplies?id=" + studentId + "'>View My Feedback</a>");
                send(exchange, html);
            } else {
                // show form
                StringBuilder sb = new StringBuilder();
                sb.append("<html><head><title>Submit Feedback</title>");
                sb.append(commonStyles());
                sb.append(commonDarkModeScript());
                sb.append("</head><body>");
                sb.append(topBar("Student Feedback", studentId, "student"));
                sb.append("<div class='container'>");
                sb.append("<h3>📝 Student Feedback Survey</h3>");
                sb.append("<form method='POST' action='/feedback?id=").append(escapeHtml(studentId)).append("'>");

                sb.append("<label>Full Name</label>");
                sb.append("<input name='name' required>");
                sb.append("<label>Department</label>");
                sb.append("<input name='department' placeholder='e.g. Computer Science'>");
                sb.append("<label>Year</label>");
                sb.append("<input name='year' placeholder='e.g. 2nd Year'>");

                // 5-point style replaced with options earlier - keep simple selects
                String[] questions = {
                    "Teaching quality of the faculty is excellent.",
                    "Course content is well-structured and clear.",
                    "Faculty encourages student participation in class.",
                    "Practical sessions/labs are helpful.",
                    "Learning resources (books/online) are adequate.",
                    "Assignments and projects are relevant.",
                    "Faculty is approachable for doubts and guidance.",
                    "Evaluation and grading are fair.",
                    "Classroom environment is conducive to learning.",
                    "College provides extra/co-curricular activities."
                };
                for (int i = 0; i < questions.length; i++) {
                    sb.append("<label>").append((i+1)).append(". ").append(escapeHtml(questions[i])).append("</label>");
                    sb.append("<select name='q").append(i+1).append("'>")
                      .append("<option>Excellent</option><option>Good</option><option>Average</option><option>Poor</option>")
                      .append("</select>");
                }

                sb.append("<label>Suggestions</label>");
                sb.append("<textarea name='suggestions' rows='3'></textarea>");
                sb.append("<button class='btn' type='submit'>Submit Feedback</button>");
                sb.append("</form>");

                sb.append("<p style='font-size:12px;color:#666;margin-top:12px;'>Note: your Student ID is <b>").append(escapeHtml(studentId)).append("</b></p>");
                sb.append("</div></body></html>");
                send(exchange, sb.toString());
            }
        }
    }

    // ----------------- FACULTY: view & reply -----------------
    static class FacultyReplyHandler implements HttpHandler {
        @Override public void handle(HttpExchange exchange) throws IOException {
            Map<String,String> q = parseQuery(exchange.getRequestURI().getQuery());
            String facultyId = q.get("id");
            if (facultyId == null) { redirect(exchange, "/"); return; }

            if ("POST".equals(exchange.getRequestMethod())) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String,String> form = parseForm(body);
                String idxStr = form.get("index");
                String replyText = form.getOrDefault("reply", "");
                try {
                    int idx = Integer.parseInt(idxStr);
                    synchronized (responses) {
                        if (idx >= 0 && idx < responses.size()) {
                            responses.get(idx).put("reply", replyText);
                        }
                    }
                } catch (NumberFormatException ignored) {}
                redirect(exchange, "/facultyReplies?id=" + facultyId);
            } else {
                StringBuilder sb = new StringBuilder();
                sb.append("<html><head><title>Faculty Replies</title>");
                sb.append(commonStyles());
                sb.append(commonDarkModeScript());
                sb.append("</head><body>");
                sb.append(topBar("Faculty Panel", facultyId, "faculty"));
                sb.append("<div class='container'>");
                sb.append("<h3>✍ All Student Feedback (Reply)</h3>");

                synchronized (responses) {
                    if (responses.isEmpty()) {
                        sb.append("<p>No feedback submitted yet.</p>");
                    } else {
                        int idx = 0;
                        for (Map<String,String> fb : responses) {
                            sb.append("<div class='card'>");
                            sb.append("<div style='display:flex;justify-content:space-between;align-items:center;'>");
                            sb.append("<div><b>").append(escapeHtml(fb.getOrDefault("name", "Unknown"))).append("</b>");
                            sb.append(" <span style='color:#666'>(ID: ").append(escapeHtml(fb.getOrDefault("studentId","-"))).append(")</span></div>");
                            sb.append("<div style='font-size:12px;color:#666;'>#").append(idx).append("</div>");
                            sb.append("</div>");

                            // show Q1..Q10 briefly (compact)
                            sb.append("<div style='margin-top:8px;font-size:13px;'>");
                            for (int i=1;i<=10;i++) {
                                String a = fb.getOrDefault("q"+i, "-");
                                sb.append("<div><b>Q").append(i).append(":</b> ").append(escapeHtml(a)).append("</div>");
                            }
                            sb.append("</div>");

                            sb.append("<div style='margin-top:8px;'><b>Suggestions:</b> ").append(escapeHtml(fb.getOrDefault("suggestions","-"))).append("</div>");

                            sb.append("<form method='POST' action='/facultyReplies?id=").append(escapeHtml(facultyId)).append("' style='margin-top:10px;'>");
                            sb.append("<input type='hidden' name='index' value='").append(idx).append("'>");
                            sb.append("<label>Reply (visible to student)</label>");
                            sb.append("<textarea name='reply' rows='3'>").append(escapeHtml(fb.getOrDefault("reply",""))).append("</textarea>");
                            sb.append("<button class='btn' type='submit'>Save Reply</button>");
                            sb.append("</form>");

                            sb.append("</div>"); // card
                            idx++;
                        }
                    }
                }

                sb.append("</div></body></html>");
                send(exchange, sb.toString());
            }
        }
    }

    // ----------------- STUDENT & ADMIN VIEW -----------------
    static class StudentRepliesHandler implements HttpHandler {
        @Override public void handle(HttpExchange exchange) throws IOException {
            Map<String,String> q = parseQuery(exchange.getRequestURI().getQuery());
            String id = q.get("id"); // if "admin" or null -> admin view
            StringBuilder sb = new StringBuilder();
            sb.append("<html><head><title>Feedback & Replies</title>");
            sb.append(commonStyles());
            sb.append(commonDarkModeScript());
            sb.append("</head><body>");
            sb.append(topBar("Feedback & Replies", (id == null ? "admin": id), (id == null ? "admin" : (userRoles.getOrDefault(id,"student")))));
            sb.append("<div class='container'>");
            sb.append("<h3>📩 Feedback & Replies</h3>");

            boolean hasFeedback = false;
            if (id == null || "admin".equals(id)) {
                // admin view - table of all
                synchronized (responses) {
                    if (!responses.isEmpty()) hasFeedback = true;
                    sb.append("<div style='overflow:auto;'>");
                    sb.append("<table style='width:100%;border-collapse:collapse;'>");
                    sb.append("<tr s
