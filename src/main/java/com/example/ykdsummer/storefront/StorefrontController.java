package com.example.ykdsummer.storefront;

import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Device;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Journey;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Session;
import com.example.ykdsummer.storefront.StorefrontIdentityService.AuthSession;
import com.example.ykdsummer.localchat.LocalChatEventStore;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontController {
    static final String DEVICE_COOKIE = "YKD_STOREFRONT_DEVICE";
    static final String SESSION_COOKIE = "YKD_STOREFRONT_SESSION";
    static final String CSRF_HEADER = "X-Storefront-CSRF";

    private final StorefrontIdentityService identities;
    private final StorefrontProperties properties;
    private final LocalChatIngressService ingress;
    private final LocalChatEventStore events;
    private final StorefrontPhotoConsentStore photoConsents;
    private StorefrontGuestFeedbackClaimService guestClaims;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setGuestClaims(StorefrontGuestFeedbackClaimService service){guestClaims=service;}

    public StorefrontController(StorefrontIdentityService identities, StorefrontProperties properties,
                                LocalChatIngressService ingress, LocalChatEventStore events,
                                StorefrontPhotoConsentStore photoConsents) {
        this.identities = identities;
        this.properties = properties;
        this.ingress = ingress;
        this.events = events;
        this.photoConsents = photoConsents;
    }

    @GetMapping("/storefront")
    public String redirect() { return "redirect:/storefront/"; }

    @GetMapping("/storefront/")
    public String page() { return "forward:/storefront/index.html"; }

    @PostMapping("/api/storefront/device/activate")
    @ResponseBody
    public ResponseEntity<?> activate(@RequestBody(required = false) ActivationRequest request,
                                      HttpServletResponse response) {
        try {
            String token = request == null ? "" : request.activationToken();
            Device device = identities.activateDevice(token);
            setCookie(response, DEVICE_COOKIE, token, Duration.ofDays(30));
            return ResponseEntity.ok(new DeviceView(true, device.storeCode(), device.storeName(),
                    device.deviceCode(), device.deviceName()));
        } catch (StorefrontIdentityService.Failure failure) {
            return error(failure);
        }
    }

    @GetMapping("/api/storefront/device")
    @ResponseBody
    public ResponseEntity<?> device(HttpServletRequest request) {
        try {
            Device device = identities.activateDevice(cookie(request, DEVICE_COOKIE));
            return ResponseEntity.ok(new DeviceView(true, device.storeCode(), device.storeName(),
                    device.deviceCode(), device.deviceName()));
        } catch (StorefrontIdentityService.Failure failure) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new DeviceView(false, "", "", "", ""));
        }
    }

    @PostMapping("/api/storefront/sessions/guest")
    @ResponseBody
    public ResponseEntity<?> guest(HttpServletRequest request, HttpServletResponse response) {
        try {
            AuthSession auth = identities.startGuest(cookie(request, DEVICE_COOKIE));
            setSessionCookie(response, auth.rawSessionToken(), auth.session().expiresAt());
            return ResponseEntity.ok(view(auth.session(), auth.csrfToken()));
        } catch (StorefrontIdentityService.Failure failure) {
            return error(failure);
        }
    }

    @PostMapping("/api/storefront/members/register")
    @ResponseBody
    public ResponseEntity<?> register(@RequestBody(required = false) RegisterRequest body,
                                      HttpServletRequest request, HttpServletResponse response) {
        try {
            RegisterRequest safe = body == null ? new RegisterRequest("", "", "") : body;
            Session previous=identities.current(cookie(request,SESSION_COOKIE),cookie(request,DEVICE_COOKIE)).orElse(null);
            AuthSession auth = identities.register(cookie(request, DEVICE_COOKIE), safe.loginName(),
                    safe.password(), safe.displayName());
            if(guestClaims!=null)guestClaims.offer(previous,auth.session());
            setSessionCookie(response, auth.rawSessionToken(), auth.session().expiresAt());
            return ResponseEntity.status(HttpStatus.CREATED).body(view(auth.session(), auth.csrfToken()));
        } catch (StorefrontIdentityService.Failure failure) {
            return error(failure);
        }
    }

    @PostMapping("/api/storefront/members/login")
    @ResponseBody
    public ResponseEntity<?> login(@RequestBody(required = false) LoginRequest body,
                                   HttpServletRequest request, HttpServletResponse response) {
        try {
            LoginRequest safe = body == null ? new LoginRequest("", "") : body;
            Session previous=identities.current(cookie(request,SESSION_COOKIE),cookie(request,DEVICE_COOKIE)).orElse(null);
            AuthSession auth = identities.login(cookie(request, DEVICE_COOKIE), safe.loginName(), safe.password());
            if(guestClaims!=null)guestClaims.offer(previous,auth.session());
            ingress.startNewConversation(auth.session().scopedUserId());
            events.clear(auth.session().scopedUserId());
            setSessionCookie(response, auth.rawSessionToken(), auth.session().expiresAt());
            return ResponseEntity.ok(view(auth.session(), auth.csrfToken()));
        } catch (StorefrontIdentityService.Failure failure) {
            return error(failure);
        }
    }

    @GetMapping("/api/storefront/session")
    @ResponseBody
    public SessionView session(HttpServletRequest request) {
        return identities.current(cookie(request, SESSION_COOKIE), cookie(request, DEVICE_COOKIE))
                .filter(session -> session.journey().active(java.time.Instant.now()))
                .map(session -> view(session, identities.csrfToken(cookie(request, SESSION_COOKIE))))
                .orElseGet(SessionView::anonymous);
    }

    @PostMapping(path = "/api/storefront/sessions/activity", consumes = "application/json")
    @ResponseBody
    public ResponseEntity<?> activity(@RequestHeader(name = CSRF_HEADER, required = false) String csrf,
                                      @RequestBody(required = false) ActivityRequest body,
                                      HttpServletRequest request, HttpServletResponse response) {
        String raw = cookie(request, SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return csrfError();
        if (body == null || body.journeyId() == null || body.journeyId().isBlank())
            return ResponseEntity.badRequest().body(new ErrorView("INVALID_REQUEST", "请指定本次体验"));
        try {
            Session renewed = identities.activity(raw, cookie(request, DEVICE_COOKIE), body.journeyId(), body.processing());
            setSessionCookie(response, raw, renewed.expiresAt());
            return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                    .body(view(renewed, identities.csrfToken(raw)));
        } catch (StorefrontIdentityService.Failure failure) { return error(failure); }
    }

    @GetMapping("/api/storefront/journeys/{journeyId}/photo-consent")
    @ResponseBody
    public ResponseEntity<?> photoConsent(@PathVariable String journeyId, HttpServletRequest request) {
        Optional<Session> current = identities.current(cookie(request, SESSION_COOKIE), cookie(request, DEVICE_COOKIE));
        if (current.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView("SESSION_NOT_ACTIVE", "当前会话已失效，请重新开始"));
        Session session = current.get();
        if (!session.journeyId().equals(journeyId)) return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView("JOURNEY_NOT_OWNED", "该穿搭任务不属于当前会话"));
        String version = properties.getPhotoProcessingConsentVersion();
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(
                new StorefrontPhotoConsentStore.ConsentView(version,
                        properties.getPhotoProcessingConsentNotice(), photoConsents.isGranted(journeyId, version)));
    }

    @PostMapping(path = "/api/storefront/sessions/idle-expire", consumes = "application/json")
    @ResponseBody
    public ResponseEntity<?> expireIdle(@RequestHeader(name = CSRF_HEADER, required = false) String csrf,
                                        @RequestBody(required = false) ActivityRequest body,
                                        HttpServletRequest request, HttpServletResponse response) {
        String raw = cookie(request, SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return csrfError();
        try {
            identities.expireIdle(raw, cookie(request, DEVICE_COOKIE), body == null ? null : body.journeyId());
            clearCookie(response, SESSION_COOKIE);
            return ResponseEntity.ok(new MessageView("IDLE_TIMEOUT", "长时间没有操作，本次体验已结束"));
        } catch (StorefrontIdentityService.Failure failure) { return error(failure); }
    }

    @PostMapping(path = "/api/storefront/journeys/{journeyId}/photo-consent",
            consumes = "application/json")
    @ResponseBody
    public ResponseEntity<?> setPhotoConsent(@PathVariable String journeyId,
            @RequestHeader(name = CSRF_HEADER, required = false) String csrf,
            @RequestBody(required = false) PhotoConsentRequest body,
            HttpServletRequest request) {
        String raw = cookie(request, SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return csrfError();
        Optional<Session> current = identities.current(raw, cookie(request, DEVICE_COOKIE));
        if (current.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView("SESSION_NOT_ACTIVE", "当前会话已失效，请重新开始"));
        Session session = current.get();
        if (!session.journeyId().equals(journeyId)) return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView("JOURNEY_NOT_OWNED", "该穿搭任务不属于当前会话"));
        if (body == null || !properties.getPhotoProcessingConsentVersion().equals(body.consentVersion())) {
            return ResponseEntity.badRequest().body(new ErrorView("CONSENT_VERSION_INVALID", "授权说明已更新，请重新查看"));
        }
        if (Boolean.TRUE.equals(body.granted())) {
            photoConsents.grant(journeyId, body.consentVersion(), properties.getPhotoProcessingConsentNotice(),
                    java.time.Instant.now());
        } else {
            photoConsents.revoke(journeyId, body.consentVersion(), java.time.Instant.now());
        }
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(
                new StorefrontPhotoConsentStore.ConsentView(body.consentVersion(),
                        properties.getPhotoProcessingConsentNotice(), Boolean.TRUE.equals(body.granted())));
    }

    @PostMapping("/api/storefront/journeys")
    @ResponseBody
    public ResponseEntity<?> newJourney(@RequestHeader(name = CSRF_HEADER, required = false) String csrf,
                                        HttpServletRequest request) {
        String raw = cookie(request, SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return csrfError();
        try {
            Optional<Session> current = identities.current(raw, cookie(request, DEVICE_COOKIE));
            if (current.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new ErrorView("SESSION_NOT_ACTIVE", "当前会话已失效，请重新开始"));
            Session before = current.get();
            if (!"MEMBER".equals(before.principalType())) return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new ErrorView("MEMBER_REQUIRED", "请先登录会员账号"));
            ingress.startNewConversation(before.scopedUserId());
            events.clear(before.scopedUserId());
            identities.startNewJourney(raw, cookie(request, DEVICE_COOKIE));
            Session session = identities.current(raw, cookie(request, DEVICE_COOKIE)).orElseThrow();
            return ResponseEntity.ok(view(session, identities.csrfToken(raw)));
        } catch (StorefrontIdentityService.Failure failure) {
            return error(failure);
        }
    }

    @PostMapping("/api/storefront/journeys/{journeyId}/end")
    @ResponseBody
    public ResponseEntity<?> endJourney(@PathVariable String journeyId,
                                        @RequestHeader(name = CSRF_HEADER, required = false) String csrf,
                                        HttpServletRequest request, HttpServletResponse response) {
        String raw = cookie(request, SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return csrfError();
        try {
            Optional<Session> current = identities.current(raw, cookie(request, DEVICE_COOKIE));
            if (current.isEmpty()) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(new ErrorView("SESSION_NOT_ACTIVE", "当前会话已失效，请重新开始"));
            }
            Session before = current.get();
            if (!before.journeyId().equals(journeyId)) return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new ErrorView("JOURNEY_NOT_OWNED", "该穿搭任务不属于当前会话"));
            ingress.startNewConversation(before.scopedUserId());
            events.clear(before.scopedUserId());
            identities.endJourney(raw, cookie(request, DEVICE_COOKIE), journeyId);
            if ("GUEST".equals(before.principalType())) clearCookie(response, SESSION_COOKIE);
            return ResponseEntity.ok(new MessageView("JOURNEY_ENDED", "本次穿搭体验已结束"));
        } catch (StorefrontIdentityService.Failure failure) {
            return error(failure);
        }
    }

    @PostMapping("/api/storefront/sessions/logout")
    @ResponseBody
    public ResponseEntity<?> logout(@RequestHeader(name = CSRF_HEADER, required = false) String csrf,
                                    HttpServletRequest request, HttpServletResponse response) {
        String raw = cookie(request, SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return csrfError();
        Optional<Session> before = identities.current(raw, cookie(request, DEVICE_COOKIE));
        before.ifPresent(session -> {
            ingress.startNewConversation(session.scopedUserId());
            events.clear(session.scopedUserId());
        });
        identities.logout(raw, cookie(request, DEVICE_COOKIE));
        clearCookie(response, SESSION_COOKIE);
        return ResponseEntity.ok(new MessageView("LOGGED_OUT", "已退出会员账号"));
    }

    private SessionView view(Session session, String csrf) {
        Journey journey = session.journey();
        return new SessionView(true, session.principalType(), session.memberDisplayName(),
                session.storeCode(), session.storeName(), session.deviceCode(), session.journeyId(),
                journey.conversationId(), journey.state(), journey.revision(),
                (journey.expiresAt().isBefore(session.expiresAt()) ? journey.expiresAt() : session.expiresAt()).toString(), csrf);
    }

    private void setSessionCookie(HttpServletResponse response, String token, java.time.Instant expiresAt) {
        long seconds = Math.max(1, Duration.between(java.time.Instant.now(), expiresAt).toSeconds());
        setCookie(response, SESSION_COOKIE, token, Duration.ofSeconds(seconds));
    }

    private void setCookie(HttpServletResponse response, String name, String value, Duration ttl) {
        Cookie cookie = new Cookie(name, value);
        cookie.setHttpOnly(true);
        cookie.setSecure(properties.isSecureCookie());
        cookie.setPath("/");
        cookie.setMaxAge((int) Math.min(Integer.MAX_VALUE, Math.max(1, ttl.toSeconds())));
        cookie.setAttribute("SameSite", "Strict");
        response.addCookie(cookie);
    }

    private void clearCookie(HttpServletResponse response, String name) {
        Cookie cookie = new Cookie(name, "");
        cookie.setHttpOnly(true);
        cookie.setSecure(properties.isSecureCookie());
        cookie.setPath("/");
        cookie.setMaxAge(0);
        cookie.setAttribute("SameSite", "Strict");
        response.addCookie(cookie);
    }

    static String cookie(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return "";
        return Arrays.stream(request.getCookies()).filter(cookie -> name.equals(cookie.getName()))
                .map(Cookie::getValue).findFirst().orElse("");
    }

    private static ResponseEntity<ErrorView> csrfError() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView("CSRF_REJECTED", "会话校验失败，请刷新页面"));
    }

    private static ResponseEntity<ErrorView> error(StorefrontIdentityService.Failure failure) {
        return ResponseEntity.status(failure.status())
                .body(new ErrorView(failure.code(), message(failure.code())));
    }

    private static String message(String code) {
        return switch (code) {
            case "DEVICE_TOKEN_REQUIRED" -> "请先激活这台门店设备";
            case "DEVICE_NOT_AUTHORIZED" -> "设备激活信息无效或已停用";
            case "MEMBER_ALREADY_EXISTS" -> "该会员登录名已经注册";
            case "INVALID_CREDENTIALS" -> "登录名或密码不正确";
            case "INVALID_LOGIN_NAME" -> "登录名需要 3 到 128 个字符且不能包含空格";
            case "INVALID_PASSWORD" -> "密码需要 10 到 128 个字符";
            case "INVALID_DISPLAY_NAME" -> "会员称呼格式不正确";
            case "MEMBER_REQUIRED" -> "请先登录会员账号";
            case "JOURNEY_NOT_OWNED" -> "该穿搭任务不属于当前会话";
            case "JOURNEY_NOT_ACTIVE" -> "该穿搭任务已经结束";
            case "IDLE_NOT_REACHED" -> "当前体验仍在进行或已切换，请刷新确认";
            default -> "当前会话已失效，请重新开始";
        };
    }

    public record ActivationRequest(String activationToken) { }
    public record RegisterRequest(String loginName, String password, String displayName) { }
    public record LoginRequest(String loginName, String password) { }
    public record PhotoConsentRequest(String consentVersion, Boolean granted) { }
    public record DeviceView(boolean active, String storeCode, String storeName,
                             String deviceCode, String deviceName) { }
    public record SessionView(boolean authenticated, String principalType, String memberDisplayName,
                              String storeCode, String storeName, String deviceCode, String journeyId,
                              String conversationId, String journeyState, long revision,
                              String journeyExpiresAt, String csrfToken) {
        static SessionView anonymous() {
            return new SessionView(false, "", "", "", "", "", "", "", "", 0, "", "");
        }
    }
    public record MessageView(String code, String message) { }
    public record ActivityRequest(String journeyId, boolean processing) { }
    public record ErrorView(String code, String message) { }
}
