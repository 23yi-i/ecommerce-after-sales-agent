package com.aftercare;

import java.time.*;
import java.util.*;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import org.apache.ibatis.annotations.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@MapperScan(basePackageClasses = Business.class, annotationClass = Mapper.class)
public class Business {
    public static void main(String[] args) { SpringApplication.run(Business.class, args); }

    @Bean
    ApplicationRunner seed(ShopMapper db, @Value("${aftercare.demo}") boolean demo) {
        return args -> {
            if (!demo) return;
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            for (Purchase order : List.of(
                    new Purchase("AC-1042", "demo-buyer", "澄空无线耳机", "audio", "2026.09", "DELIVERED", now.minusDays(2)),
                    new Purchase("AC-1018", "demo-buyer", "远山通勤背包", "bags", "2026.06", "DELIVERED", now.minusDays(3)),
                    new Purchase("AC-1006", "demo-buyer", "微光有线耳机", "audio", "2026.06", "DELIVERED", now.minusDays(12)))) {
                if (db.findOrder(order.id(), order.owner()) == null) db.insertOrder(order);
            }
        };
    }
}

record Purchase(String id, String owner, String product, String category, String policyVersion,
                String purchaseStatus, LocalDateTime receivedAt) {}
record Sale(String id, String orderId, String owner, String requestKey,
            String reason, String state, LocalDateTime createdAt) {}
record Apply(String orderId, String requestKey, String reason, Boolean opened) {}

@Mapper
interface ShopMapper {
    String ORDERS = "SELECT id, owner_id AS owner, product, category, policy_version, purchase_status, received_at FROM shop_order ";
    String SALES = "SELECT id, order_id, owner_id AS owner, request_key, reason, state, created_at FROM after_sale ";

    @Select(ORDERS + "WHERE owner_id = #{owner} ORDER BY id DESC")
    List<Purchase> orders(String owner);

    @Select(ORDERS + "WHERE id = #{id} AND owner_id = #{owner}")
    Purchase findOrder(String id, String owner);

    @Select(ORDERS + "WHERE id = #{id} AND owner_id = #{owner} FOR UPDATE")
    Purchase lockOrder(String id, String owner);

    @Insert("INSERT INTO shop_order VALUES (#{id}, #{owner}, #{product}, #{category}, #{policyVersion}, #{purchaseStatus}, #{receivedAt})")
    void insertOrder(Purchase purchase);

    @Select(SALES + "WHERE owner_id = #{owner} AND request_key = #{key}")
    Sale byKey(String owner, String key);

    @Select(SALES + "WHERE order_id = #{orderId} AND owner_id = #{owner}")
    Sale byOrder(String owner, String orderId);

    @Select(SALES + "WHERE owner_id = #{owner} ORDER BY created_at DESC")
    List<Sale> sales(String owner);

    @Insert("INSERT INTO after_sale VALUES (#{id}, #{orderId}, #{owner}, #{requestKey}, #{reason}, #{state}, #{createdAt})")
    void insertSale(Sale sale);
}

@Service
class SaleService {
    private final ShopMapper db;
    SaleService(ShopMapper db) { this.db = db; }

    @Transactional
    public Sale create(String owner, Apply apply) {
        if (apply.orderId() == null || apply.requestKey() == null || apply.opened() == null ||
                apply.reason() == null || apply.reason().isBlank() || apply.reason().length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "申请字段不完整");
        }
        try { UUID.fromString(apply.requestKey()); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "申请编号无效"); }

        Purchase order = db.lockOrder(apply.orderId(), owner);
        if (order == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        Sale existing = db.byKey(owner, apply.requestKey());
        if (existing != null) {
            if (!existing.orderId().equals(order.id()) || !existing.reason().equals(apply.reason())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "申请编号已被其他请求使用");
            }
            return existing;
        }
        if (db.byOrder(owner, order.id()) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该订单已提交售后");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        boolean supported = Set.of("2026.06", "2026.09").contains(order.policyVersion());
        if (!supported || !"DELIVERED".equals(order.purchaseStatus()) ||
                now.isAfter(order.receivedAt().plusDays(7)) ||
                ("audio".equals(order.category()) && apply.opened())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "按当前订单规则无法提交无理由退货");
        }
        Sale sale = new Sale(UUID.randomUUID().toString(), order.id(), owner, apply.requestKey(),
                apply.reason(), "SUBMITTED", now);
        db.insertSale(sale);
        return sale;
    }
}

@RestController
@RequestMapping("/api")
class ShopApi {
    private static final String ISSUER = "aftercare-business";
    private final ShopMapper db;
    private final SaleService sales;
    private final StringRedisTemplate redis;
    private final byte[] jwtKey;
    private final boolean demo;
    private final boolean redisEnabled;

    ShopApi(ShopMapper db, SaleService sales, StringRedisTemplate redis,
            @Value("${aftercare.demo}") boolean demo,
            @Value("${aftercare.redis-enabled}") boolean redisEnabled,
            @Value("${aftercare.jwt-secret}") String secret) {
        this.db = db;
        this.sales = sales;
        this.redis = redis;
        this.demo = demo;
        this.redisEnabled = redisEnabled;
        if (secret.isBlank() && demo) {
            jwtKey = new byte[32];
            new java.security.SecureRandom().nextBytes(jwtKey);
        } else {
            jwtKey = secret.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (jwtKey.length < 32) throw new IllegalArgumentException("JWT secret must be at least 32 bytes");
        }
    }

    @PostMapping("/demo-session")
    Map<String, String> demoSession() throws JOSEException {
        if (!demo) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String id = UUID.randomUUID().toString();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .issuer(ISSUER).subject("demo-buyer").jwtID(id)
                .expirationTime(Date.from(Instant.now().plusSeconds(3600))).build());
        jwt.sign(new MACSigner(jwtKey));
        if (redisEnabled) redis.opsForValue().set("aftercare:session:" + id, "demo-buyer", Duration.ofHours(1));
        return Map.of("token", jwt.serialize());
    }

    private String owner(String authorization) {
        try {
            if (!authorization.startsWith("Bearer ")) throw new IllegalArgumentException();
            SignedJWT jwt = SignedJWT.parse(authorization.substring(7));
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(new MACVerifier(jwtKey))) {
                throw new IllegalArgumentException();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!ISSUER.equals(claims.getIssuer()) || claims.getSubject() == null ||
                    claims.getExpirationTime() == null || !claims.getExpirationTime().after(new Date())) {
                throw new IllegalArgumentException();
            }
            if (redisEnabled && !claims.getSubject().equals(redis.opsForValue().get("aftercare:session:" + claims.getJWTID()))) {
                throw new IllegalArgumentException();
            }
            return claims.getSubject();
        } catch (JOSEException | java.text.ParseException | IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请重新登录");
        }
    }

    @GetMapping("/orders") List<Purchase> orders(@RequestHeader("Authorization") String auth) {
        return db.orders(owner(auth));
    }

    @GetMapping("/orders/{id}") Purchase order(@RequestHeader("Authorization") String auth, @PathVariable String id) {
        Purchase purchase = db.findOrder(id, owner(auth));
        if (purchase == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        return purchase;
    }

    @GetMapping("/after-sales") List<Sale> list(@RequestHeader("Authorization") String auth) {
        return db.sales(owner(auth));
    }

    @PostMapping("/after-sales") Sale submit(@RequestHeader("Authorization") String auth, @RequestBody Apply apply) {
        String user = owner(auth);
        try { return sales.create(user, apply); }
        catch (DuplicateKeyException e) {
            Sale existing = db.byKey(user, apply.requestKey());
            if (existing != null && existing.orderId().equals(apply.orderId()) && existing.reason().equals(apply.reason())) {
                return existing;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "申请已提交或请求编号已使用");
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ResponseEntity<Map<String, String>> error(ResponseStatusException e) {
        return org.springframework.http.ResponseEntity.status(e.getStatusCode())
                .body(Map.of("detail", Objects.requireNonNullElse(e.getReason(), "请求失败")));
    }
}
