package com.itmentorcommunityplatform.authservice.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.HmacAlgorithms;
import org.apache.commons.codec.digest.HmacUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class TelegramInitDataValidator {

    private final ObjectMapper objectMapper;

    @Value("${telegram.bot-token}")
    private String botToken;

    @Value("${validate-telegram-initdata-timestamp}")
    private boolean timestampValidationEnabled;

    @PostConstruct
    public void checkEnv() {
        if (botToken == null || botToken.isBlank()) {
            throw new IllegalStateException("TELEGRAM_BOT_TOKEN is missing or invalid. Application cannot start.");
        }
    }

    public TelegramInitData validateAndParse(String initData, long expirationSeconds)
            throws InvalidInitDataException {
        Map<String, String> data = parseInitData(initData);
        validateHash(data);
        validateAuthDate(data, expirationSeconds);

        TelegramInitData userInitData = extractUserData(data);

        log.info("Successfully parsed Telegram initData: userId={}, username={}, firstName={}, lastName={}",
                userInitData.telegramUserId(), userInitData.telegramUsername(), userInitData.firstName(), userInitData.lastName());

        return userInitData;
    }

    private Map<String, String> parseInitData(String initData) {
        if (initData.startsWith("initData=")) {
            initData = URLDecoder.decode(initData.substring("initData=".length()), StandardCharsets.UTF_8);
        }

        Map<String, String> map = new HashMap<>();
        String[] pairs = initData.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf('=');
            if (idx <= 0){
                continue;
            }
            String key = pair.substring(0, idx);
            String rawValue = pair.substring(idx + 1);
            String value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
            map.put(key, value);
        }

        log.info("Parsed initData map");
        return map;
    }

    private void validateHash(Map<String, String> data) {
        String receivedHash = data.remove("hash");
        if (receivedHash == null) {
            throw new InvalidInitDataException("Missing hash");
        }

        String dataCheckString = data.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("\n"));

        byte[] secretKey = new HmacUtils(HmacAlgorithms.HMAC_SHA_256, "WebAppData".getBytes(StandardCharsets.UTF_8))
                .hmac(botToken.getBytes(StandardCharsets.UTF_8));


        String calculatedHash = new HmacUtils(HmacAlgorithms.HMAC_SHA_256, secretKey)
                .hmacHex(dataCheckString);

        if (!calculatedHash.equalsIgnoreCase(receivedHash)) {
            throw new InvalidInitDataException("Invalid hash");
        }
    }

    private void validateAuthDate(Map<String, String> data, long expirationSeconds) {
        String authDateStr = data.get("auth_date");
        if (authDateStr == null) {
            throw new InvalidInitDataException("Missing auth_date");
        }
        final long authDate;
        try {
            authDate = Long.parseLong(authDateStr);
        } catch (NumberFormatException e) {
            throw new InvalidInitDataException("Invalid auth_date");
        }
        long now = System.currentTimeMillis() / 1000;

        if (authDate > now + 300) {
            throw new InvalidInitDataException("Invalid auth_date: from the future");
        }

        if (now - authDate > expirationSeconds && timestampValidationEnabled) {
            throw new InvalidInitDataException("InitData expired");
        }
    }

    private TelegramInitData extractUserData(Map<String, String> data) {
        try {
            String userJson = data.get("user");
            if (userJson == null) {
                throw new InvalidInitDataException("Missing user");
            }

            JsonNode userData = objectMapper.readTree(userJson);

            long id = userData.get("id").asLong();
            String username = userData.path("username").asText(null);
            String firstName = userData.path("first_name").asText(null);
            String lastName = userData.path("last_name").asText(null);
            String photoUrl = userData.path("photo_url").asText(null);

            return new TelegramInitData(id, username, firstName, lastName, photoUrl);
        } catch (Exception e) {
            throw new InvalidInitDataException("Invalid user JSON");
        }
    }
}
