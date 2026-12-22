package com.wellnessapp;

import tools.jackson.databind.ObjectMapper;
import com.wellnessapp.entity.*;
import com.wellnessapp.repository.*;
import com.wellnessapp.security.JwtTokenProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Manual, isolated process benchmark. Never connects to the configured production database. */
public class MemoryBenchmark {
    private record Member(String token, Long photoId) {}

    public static void main(String[] args) throws Exception {
        var options = new ArrayList<>(List.of(args));
        options.addAll(List.of("--spring.config.location=classpath:application.properties", "--spring.config.import=optional:classpath:memory-benchmark-no-local.properties",
                "--spring.datasource.url=jdbc:h2:mem:memory-probe;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                "--spring.datasource.username=sa", "--spring.datasource.password=", "--spring.datasource.driver-class-name=org.h2.Driver",
                "--app.jwt.secret=d2VsbG5lc3MtYXBwLWRldmVsb3BtZW50LXNlY3JldC1rZXktMjAyNg==",
                "--app.admin.initial-password=benchmark-only-password", "--app.demo.seed-enabled=false",
                "--app.push.enabled=false", "--app.web-push.enabled=false", "--app.mail.enabled=false", "--app.gemini.api-key=",
                "--server.address=127.0.0.1", "--server.port=0", "--debug=false", "--logging.level.root=WARN",
                "--logging.level.org.springframework=WARN", "--logging.level.org.hibernate=WARN", "--logging.level.com.wellnessapp=WARN"));
        try (var context = (ServletWebServerApplicationContext) SpringApplication.run(WellnessAppApplication.class, options.toArray(String[]::new))) {
            var users = context.getBean(UserRepository.class);
            var profiles = context.getBean(UserProfileRepository.class);
            var plans = context.getBean(PlanRepository.class);
            var items = context.getBean(PlanItemRepository.class);
            var meals = context.getBean(MealRepository.class);
            var posts = context.getBean(MealPostRepository.class);
            var database = context.getBean(JdbcTemplate.class);
            var tokens = context.getBean(JwtTokenProvider.class);
            var json = context.getBean(ObjectMapper.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var day = LocalDate.now(context.getBean(ZoneId.class));
            var members = new ArrayList<Member>();
            for (int index = 0; index < Integer.getInteger("benchmark.members", 35); index++) {
                final int memberIndex = index;
                members.add(transaction.execute(status -> {
                    var user = users.save(User.builder().fullName("Benchmark " + memberIndex).email("memory-" + memberIndex + "@example.test")
                            .passwordHash("unused").role(User.Role.USER).status(User.Status.ACTIVE).emailVerifiedAt(Instant.now()).build());
                    String key = UUID.randomUUID() + ".jpg";
                    byte[] photo = new byte[Integer.getInteger("benchmark.photo-bytes", 128 * 1024)]; photo[0] = (byte) 255; photo[1] = (byte) 216; photo[2] = (byte) 255;
                    database.update("insert into media_objects (media_key, content) values (?, ?)", key, photo);
                    profiles.save(UserProfile.builder().user(user).goal("Healthy routine").waterGoalMl(2000)
                            .photoMediaKey(key).photoContentType("image/jpeg").photoSize((long) photo.length).photoOriginalName("fixture.jpg").build());
                    var plan = plans.save(Plan.builder().user(user).title("Daily routine").goal("").active(true)
                            .startDate(day.minusDays(14)).endDate(day.plusDays(30)).build());
                    for (int slot = 0; slot < 3; slot++) {
                        String type = List.of("Breakfast", "Lunch", "Dinner").get(slot);
                        var item = items.save(PlanItem.builder().plan(plan).type(PlanItem.Type.MEAL).mealType(type)
                                .title(type).detail(type).scheduledTime(LocalTime.of(8 + slot * 5, 0)).calories(350).proteinGrams(20).sortOrder(slot).build());
                        for (int age = 0; age < 14; age++) meals.save(Meal.builder().user(user).planItem(item).type(type).name(type)
                                .mealDate(day.minusDays(age)).mealTime(item.getScheduledTime()).calories(350).proteinGrams(20).consumed(age > 0).build());
                    }
                    var post = posts.save(MealPost.builder().user(user).mealType("Outside food").mealName("Fruit")
                            .calories(BigDecimal.valueOf(100)).proteinGrams(BigDecimal.ONE).carbsGrams(BigDecimal.TEN).fatGrams(BigDecimal.ZERO)
                            .postedAt(Instant.now()).mediaKey(key).mediaOriginalName("fixture.jpg").mediaContentType("image/jpeg")
                            .mediaSize((long)photo.length).clientRequestId(UUID.randomUUID().toString()).build());
                    return new Member(tokens.generate(user.getEmail(), "ROLE_USER", 0L), post.getId());
                }));
            }
            var admin = users.findByEmailIgnoreCase("admin@mr-care.app").orElseThrow();
            String adminToken = tokens.generate(admin.getEmail(), "ROLE_ADMIN", 0L);
            String base = "http://127.0.0.1:" + context.getWebServer().getPort() + "/api";
            var fixture = java.nio.file.Path.of("target/memory-benchmarks/fixture-" + ProcessHandle.current().pid() + ".json");
            java.nio.file.Files.createDirectories(fixture.getParent());
            java.nio.file.Files.writeString(fixture, json.writeValueAsString(Map.of("base", base, "adminToken", adminToken, "members", members)));
            System.out.println("BENCHMARK_READY " + json.writeValueAsString(Map.of("fixture", fixture.toAbsolutePath().toString())));
            // The load generator runs in Python, outside this process, so its
            // client buffers and worker threads are not counted as server RAM.
            var commands = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            for (String command; (command = commands.readLine()) != null;) {
                phase(json, command, context.getBean(com.wellnessapp.service.MediaStorageService.class).photoCacheStats());
                if ("finished".equals(command)) break;
            }
            java.nio.file.Files.deleteIfExists(fixture);
        }
    }

    private static void phase(ObjectMapper json, String name, Map<String, Long> cache) throws Exception {
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        System.out.println("BENCHMARK_PHASE " + json.writeValueAsString(Map.of("phase", name, "photoCache", cache, "heapUsed", heap.getUsed(),
                "heapCommitted", heap.getCommitted(), "nonHeapUsed", ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed(),
                "threads", ManagementFactory.getThreadMXBean().getThreadCount(),
                "gcTimeMs", ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum())));
    }
}
