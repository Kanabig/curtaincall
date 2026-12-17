package io.github.kanabig.curtaincall.round;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 테스트용 gateway. 가입·로그인, 관리 API, 대기열, 점유·주문·결제를 메모리로 흉내 낸다. seat-status는 점유(held)를 숨겨 봇이 이미 점유된 좌석을 고르게 한다(충돌을 확실히 만든다).
 */
class FakeGateway implements AutoCloseable {

    static final String ADMIN_EMAIL = "admin@test.local";
    static final String ADMIN_PASSWORD = "admin-password";
    static final long SESSION_ID = 9001;

    private static final Pattern PATH_ID = Pattern.compile("/([^/]+)$");

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpServer server;
    private final int seatCount;
    /** 템플릿 등급. 앞쪽부터다. */
    private final List<Map<String, Object>> grades =
            List.of(Map.of("name", "VIP", "upToDepth", 500), Map.of("name", "R", "upToDepth", 1000));

    private final Map<String, String> users = new ConcurrentHashMap<>();
    private final Map<String, Long> userIds = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong nextUserId = new java.util.concurrent.atomic.AtomicLong(1000);
    final List<String> paths = new CopyOnWriteArrayList<>();
    final List<JsonNode> createRequests = new CopyOnWriteArrayList<>();
    final AtomicInteger signUps = new AtomicInteger();
    final AtomicInteger closes = new AtomicInteger();
    /** Idempotency-Key → 만든 회차. 삭제하면 빠진다. */
    final Map<String, Long> sessionsByKey = new ConcurrentHashMap<>();
    /** 생성 요청에 실려 온 키(재요청 포함). */
    final List<String> createKeys = new CopyOnWriteArrayList<>();
    /** 처음 N번의 생성은 회차를 만들고 응답 없이 연결을 끊는다. */
    final AtomicInteger dropCreateResponses = new AtomicInteger();

    final java.util.List<Long> deletedSessions = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile int deleteStatus = 204;
    /** 회차 삭제 응답을 이만큼 늦춘다. */
    volatile long deleteDelayMillis;
    /** 처음 N번의 로그인을 429로 거절한다. */
    final AtomicInteger throttleLogins = new AtomicInteger();

    final AtomicInteger failSeatMaps = new AtomicInteger();

    private volatile Instant openAt = Instant.MAX;
    /** 한 번이라도 전석이 팔렸다. */
    private volatile boolean everSoldOut;

    private final Object lock = new Object();
    private final Map<Long, String> heldBy = new HashMap<>();
    private final Set<Long> sold = new HashSet<>();
    private final Map<String, List<Long>> holds = new HashMap<>();
    private final Map<String, String> orders = new HashMap<>();
    /** 같은 좌석이 두 번 팔리면 올린다. 가짜 서버가 틀리지 않았음을 확인하는 용도다. */
    final AtomicInteger doubleSold = new AtomicInteger();
    /** 대기열에 들어온 계정. 뛴 봇 수를 센다. */
    final Set<String> enteredUsers = ConcurrentHashMap.newKeySet();
    /** 예매 ID → 확정한 좌석과 주인. 취소하면 CANCELLED로 바꾸고 좌석을 판매 가능으로 돌린다. */
    private final Map<String, FakeReservation> reservations = new HashMap<>();
    /** 취소로 풀린 좌석 수(누적). */
    final AtomicInteger cancels = new AtomicInteger();
    /** 매진 대기 중이던 계정이 취소로 풀린 뒤 입장 판정을 받은 횟수. */
    final AtomicInteger admissionsAfterRelease = new AtomicInteger();

    private record FakeReservation(String owner, List<Long> seatIds, String[] status) {}

    FakeGateway(int seatCount) throws IOException {
        this.seatCount = seatCount;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    int soldCount() {
        synchronized (lock) {
            return sold.size();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        paths.add(method + " " + path);
        JsonNode body = readBody(ex);
        String user = user(ex);
        try {
            if (method.equals("POST") && path.equals("/api/v1/users")) {
                signUp(ex, body);
            } else if (method.equals("POST") && path.equals("/api/v1/auth/login")) {
                login(ex, body);
            } else if (method.equals("GET") && path.startsWith("/api/v1/layouts/")) {
                layout(ex, path);
            } else if (method.equals("POST") && path.equals("/api/v1/admin/sessions")) {
                createSession(ex, body, user);
            } else if (method.equals("POST") && path.matches("/api/v1/admin/sessions/\\d+/close")) {
                closes.incrementAndGet();
                send(ex, 200, Map.of("status", "CLOSING"));
            } else if (method.equals("GET") && path.equals("/api/v1/admin/sessions")) {
                findSession(ex);
            } else if (method.equals("DELETE") && path.matches("/api/v1/admin/sessions/\\d+")) {
                if (deleteDelayMillis > 0) {
                    try {
                        Thread.sleep(deleteDelayMillis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (deleteStatus < 300 || deleteStatus == 404) {
                    long id = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
                    deletedSessions.add(id);
                    sessionsByKey.values().removeIf(created -> created == id);
                }
                send(
                        ex,
                        deleteStatus,
                        deleteStatus < 300
                                ? null
                                : problem(deleteStatus == 409 ? "SESSION_NOT_CLOSED" : "SESSION_NOT_FOUND"));
            } else if (path.endsWith("/seat-map")) {
                seatMap(ex);
            } else if (method.equals("POST") && path.endsWith("/entries")) {
                enteredUsers.add(String.valueOf(user));
                enter(ex);
            } else if (path.endsWith("/entries/me")) {
                entryStatus(ex, user);
            } else if (method.equals("GET") && path.equals("/api/v1/reservations")) {
                listReservations(ex, user);
            } else if (method.equals("GET") && path.startsWith("/api/v1/reservations/")) {
                reservation(ex, path);
            } else if (method.equals("POST") && path.matches("/api/v1/reservations/[^/]+/cancel")) {
                cancel(ex, path, user);
            } else if (path.endsWith("/seat-status")) {
                seatStatus(ex);
            } else if (method.equals("POST") && path.endsWith("/holds")) {
                hold(ex, body, user);
            } else if (method.equals("DELETE") && path.startsWith("/api/v1/holds/")) {
                release(ex, path);
            } else if (method.equals("POST") && path.equals("/api/v1/orders")) {
                order(ex, body);
            } else if (method.equals("POST") && path.endsWith("/payment")) {
                send(ex, 202, Map.of("status", "PAYMENT_REQUESTED"));
            } else if (method.equals("GET") && path.startsWith("/api/v1/orders/")) {
                orderStatus(ex, path, user);
            } else {
                send(ex, 404, problem("NOT_FOUND"));
            }
        } catch (RuntimeException e) {
            send(ex, 500, problem("INTERNAL_ERROR"));
        }
    }

    private void signUp(HttpExchange ex, JsonNode body) throws IOException {
        String email = body.path("email").asString();
        if (users.putIfAbsent(email, body.path("password").asString()) != null) {
            send(ex, 409, problem("EMAIL_DUPLICATED"));
            return;
        }
        signUps.incrementAndGet();
        send(ex, 201, Map.of("email", email));
    }

    private void login(HttpExchange ex, JsonNode body) throws IOException {
        if (throttleLogins.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            ex.getResponseHeaders().add("Retry-After", "1");
            send(ex, 429, problem("TOO_MANY_REQUESTS"));
            return;
        }
        String email = body.path("email").asString();
        String password = body.path("password").asString();
        boolean admin = email.equals(ADMIN_EMAIL) && password.equals(ADMIN_PASSWORD);
        if (!admin && !password.equals(users.get(email))) {
            send(ex, 401, problem("INVALID_CREDENTIALS"));
            return;
        }
        send(ex, 200, Map.of("accessToken", tokenFor(admin ? "admin" : email), "refreshToken", "r", "expiresIn", 1800));
    }

    private void layout(HttpExchange ex, String path) throws IOException {
        if (path.endsWith("/MISSING@1")) {
            send(ex, 404, problem("LAYOUT_NOT_FOUND"));
            return;
        }
        send(ex, 200, Map.of("key", id(path), "seatCount", seatCount, "grades", grades, "floors", List.of()));
    }

    private void createSession(HttpExchange ex, JsonNode body, String user) throws IOException {
        if (!"admin".equals(user)) {
            send(ex, 403, problem("FORBIDDEN"));
            return;
        }
        if (body.path("layoutKey").asString("").equals("REJECTED@1")) {
            send(ex, 400, problem("GRADE_MISMATCH"));
            return;
        }
        String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
        createKeys.add(key);
        if (sessionsByKey.containsKey(key)) {
            send(ex, 200, Map.of("sessionId", sessionsByKey.get(key)));
            return;
        }
        sessionsByKey.put(key, SESSION_ID);
        createRequests.add(body);
        openAt = Instant.parse(body.path("saleOpenAt").asString());
        synchronized (lock) {
            heldBy.clear();
            sold.clear();
            holds.clear();
            orders.clear();
            reservations.clear();
            everSoldOut = false;
        }
        Map<String, Object> response = new HashMap<>();
        response.put("sessionId", SESSION_ID);
        if (dropCreateResponses.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            ex.close();
            return;
        }
        send(ex, 201, response);
    }

    private void findSession(HttpExchange ex) throws IOException {
        Long id = sessionsByKey.get(ex.getRequestURI().getQuery().replace("clientKey=", ""));
        if (id == null) {
            send(ex, 404, problem("SESSION_NOT_FOUND"));
            return;
        }
        send(ex, 200, Map.of("sessionId", id));
    }

    private void seatMap(HttpExchange ex) throws IOException {
        if (failSeatMaps.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            send(ex, 500, problem("INTERNAL_ERROR"));
            return;
        }
        List<Map<String, Object>> seats = new ArrayList<>();
        for (int i = 0; i < seatCount; i++) {
            seats.add(Map.of("seatId", 100L + i, "section", i < seatCount / 2 ? "A" : "B", "row", "1", "number", i));
        }
        send(ex, 200, seats);
    }

    private void enter(HttpExchange ex) throws IOException {
        if (Instant.now().isBefore(openAt)) {
            send(ex, 409, problem("SALE_NOT_OPENED"));
            return;
        }
        send(ex, 200, Map.of("status", "WAITING", "position", 1, "ahead", 0, "etaSeconds", 0, "pollAfterMs", 200));
    }

    private void seatStatus(HttpExchange ex) throws IOException {
        synchronized (lock) {
            send(ex, 200, Map.of("version", 1, "held", List.of(), "sold", new ArrayList<>(sold)));
        }
    }

    private void hold(HttpExchange ex, JsonNode body, String user) throws IOException {
        if (ex.getRequestHeaders().getFirst("X-Entry-Token") == null) {
            send(ex, 403, problem("ENTRY_TOKEN_INVALID"));
            return;
        }
        List<Long> ids = new ArrayList<>();
        body.path("seatIds").forEach(id -> ids.add(id.asLong()));
        synchronized (lock) {
            for (long id : ids) {
                if (heldBy.containsKey(id) || sold.contains(id)) {
                    send(ex, 409, problem("SEAT_ALREADY_HELD"));
                    return;
                }
            }
            String holdId = UUID.randomUUID().toString();
            ids.forEach(id -> heldBy.put(id, holdId));
            holds.put(holdId, ids);
            send(
                    ex,
                    201,
                    Map.of(
                            "holdId",
                            holdId,
                            "seatIds",
                            ids,
                            "expiresAt",
                            Instant.now().plusSeconds(300).toString()));
        }
    }

    private void release(HttpExchange ex, String path) throws IOException {
        String holdId = id(path);
        synchronized (lock) {
            List<Long> ids = holds.remove(holdId);
            if (ids != null) {
                ids.forEach(heldBy::remove);
            }
        }
        send(ex, 204, null);
    }

    private void order(HttpExchange ex, JsonNode body) throws IOException {
        String orderId = UUID.randomUUID().toString();
        synchronized (lock) {
            orders.put(orderId, body.path("holdId").asString());
        }
        send(ex, 201, Map.of("orderId", orderId, "amount", 1000, "status", "PENDING_PAYMENT"));
    }

    private void orderStatus(HttpExchange ex, String path, String user) throws IOException {
        String orderId = id(path);
        synchronized (lock) {
            List<Long> ids = holds.get(orders.get(orderId));
            if (ids == null) {
                send(ex, 200, Map.of("orderId", orderId, "status", "EXPIRED", "seatIds", List.of()));
                return;
            }
            for (long id : ids) {
                if (!sold.add(id)) {
                    doubleSold.incrementAndGet();
                }
            }
            if (sold.size() >= seatCount) {
                everSoldOut = true;
            }
            reservations.put(
                    "r-" + orderId, new FakeReservation(user, new ArrayList<>(ids), new String[] {"CONFIRMED"}));
            send(ex, 200, Map.of("orderId", orderId, "status", "CONFIRMED", "seatIds", ids));
        }
    }

    /** 전부 팔렸으면 대기자에게 매진을 알리고, 아니면 입장시킨다. 매진이 풀린 뒤 입장은 따로 센다. */
    private void entryStatus(HttpExchange ex, String user) throws IOException {
        boolean full;
        synchronized (lock) {
            full = sold.size() >= seatCount;
        }
        if (full) {
            send(ex, 200, Map.of("status", "SOLD_OUT", "position", 1, "pollAfterMs", 200));
            return;
        }
        if (everSoldOut) {
            admissionsAfterRelease.incrementAndGet();
        }
        send(ex, 200, Map.of("status", "ADMITTED", "entryToken", "entry-" + user, "expiresAt", "x"));
    }

    private void listReservations(HttpExchange ex, String user) throws IOException {
        List<Map<String, Object>> items = new ArrayList<>();
        synchronized (lock) {
            reservations.forEach((id, r) -> {
                if (r.owner().equals(user) && r.status()[0].equals("CONFIRMED")) {
                    items.add(Map.of(
                            "reservationId",
                            id,
                            "sessionId",
                            SESSION_ID,
                            "seatIds",
                            r.seatIds(),
                            "status",
                            r.status()[0]));
                }
            });
        }
        send(ex, 200, Map.of("items", items, "page", 0, "size", 50));
    }

    private void reservation(HttpExchange ex, String path) throws IOException {
        synchronized (lock) {
            FakeReservation r = reservations.get(id(path));
            if (r == null) {
                send(ex, 404, problem("RESERVATION_NOT_FOUND"));
                return;
            }
            send(ex, 200, Map.of("reservationId", id(path), "status", r.status()[0]));
        }
    }

    private void cancel(HttpExchange ex, String path, String user) throws IOException {
        String reservationId = path.split("/")[4];
        synchronized (lock) {
            FakeReservation r = reservations.get(reservationId);
            if (r == null || !r.owner().equals(user)) {
                send(ex, 404, problem("RESERVATION_NOT_FOUND"));
                return;
            }
            if (r.status()[0].equals("CONFIRMED")) {
                r.status()[0] = "CANCELLED";
                r.seatIds().forEach(id -> {
                    sold.remove(id);
                    heldBy.remove(id);
                });
                cancels.incrementAndGet();
            }
            send(ex, 202, Map.of("reservationId", reservationId, "status", "CANCEL_REQUESTED"));
        }
    }

    private static String id(String path) {
        Matcher m = PATH_ID.matcher(path);
        return m.find() ? m.group(1) : "";
    }

    /** 실제 토큰처럼 본문의 sub에 사용자 ID가 들어 있는 JWT 모양. 서명은 검증하지 않는다. */
    private String tokenFor(String user) {
        long id = userIds.computeIfAbsent(user, k -> nextUserId.getAndIncrement());
        String payload = "{\"sub\":\"" + id + "\",\"u\":\"" + user + "\"}";
        return "h." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes()) + ".s";
    }

    /** 가짜 gateway가 이메일마다 정해 준 사용자 ID. */
    long userIdOf(String email) {
        return userIds.getOrDefault(email, -1L);
    }

    private String user(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer h.")) {
            return null;
        }
        String payload = new String(java.util.Base64.getUrlDecoder().decode(auth.split("\\.")[1]));
        return mapper.readTree(payload).path("u").asString();
    }

    private JsonNode readBody(HttpExchange ex) throws IOException {
        byte[] bytes = ex.getRequestBody().readAllBytes();
        return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
    }

    private static Map<String, Object> problem(String code) {
        return Map.of("code", code, "detail", code);
    }

    private void send(HttpExchange ex, int status, Object body) throws IOException {
        if (body == null) {
            ex.sendResponseHeaders(status, -1);
            ex.close();
            return;
        }
        byte[] bytes = mapper.writeValueAsBytes(body);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
