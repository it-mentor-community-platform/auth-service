package com.itmentorcommunityplatform.authservice.auth;

import com.itmentorcommunityplatform.authservice.constant.Role;
import com.itmentorcommunityplatform.authservice.entity.User;
import com.itmentorcommunityplatform.authservice.kafka.AuthEventProducer;
import com.itmentorcommunityplatform.authservice.kafka.UserAuthenticatedEvent;
import com.itmentorcommunityplatform.authservice.kafka.UserCreatedEvent;
import com.itmentorcommunityplatform.authservice.kafka.exception.KafkaSendException;
import com.itmentorcommunityplatform.authservice.mapper.UserMapper;
import com.itmentorcommunityplatform.authservice.repository.UserRepository;
import com.itmentorcommunityplatform.authservice.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class TelegramAuthService {

    private final TelegramInitDataValidator validator;
    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final UserMapper userMapper;
    private final AuthEventProducer kafkaEventProducer;

    @Value("${telegram.init-data-expiration-seconds}")
    private long expirationSeconds;

    @Value("${telegram.admins}")
    private List<Long> adminsIds;

    @Transactional
    public AuthResponseDto authenticateByTelegram(String initData) {
        try {
            log.info("Starting Telegram authentication process...");
            TelegramInitData telegramInitData = validator.validateAndParse(initData, expirationSeconds);

            String telegramUsername = telegramInitData.telegramUsername();
            Long telegramUserId = telegramInitData.telegramUserId();
            String firstName = telegramInitData.firstName();
            String lastName = telegramInitData.lastName();
            String photoUrl = telegramInitData.photoUrl();
            log.info("InitData validated successfully for telegramUserId={}", telegramUserId);

            Optional<UserRolesDto> existingUser = userRepository.findUserRolesByTelegramUserId(telegramUserId);
            boolean isNewUser = existingUser.isEmpty();
            UserRolesDto userRolesDto = existingUser
                    .orElseGet(() -> createNewUserWithRole(telegramUserId, telegramUsername, firstName, lastName, photoUrl));

            log.info("User Roles = {}", userRolesDto.roles());

            String token = jwtService.generateToken(telegramUserId, userRolesDto.roles(), telegramUsername);
            log.info("JWT token generated for userId={}", userRolesDto.id());

            UserResponseDto userResponseDto = userMapper.toResponseDto(userRolesDto);

            if (!isNewUser) {
                sendAuthenticationMessageToKafka(telegramUserId, telegramUsername, firstName, lastName, photoUrl, userRolesDto.roles());
            }
            log.info("User successfully authenticated via Telegram");

            return new AuthResponseDto(token, userResponseDto);
        } catch (InvalidInitDataException e) {
            log.error("Telegram authentication failed: {}", e.getMessage());
            throw e;
        } catch (KafkaSendException e) {
            log.error("Telegram authentication failed while sending message to kafka", e);
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Authentication failed", e);
        }
    }

    private UserRolesDto createNewUserWithRole(Long telegramUserId, String telegramUsername,
                                               String firstName, String lastName, String photoUrl) {
        User saved = userRepository.save(new User(telegramUserId));
        log.info("New user created with id={}", saved.getId());
        kafkaEventProducer.sendUserCreated(new UserCreatedEvent(telegramUserId, telegramUsername, firstName, lastName, photoUrl));
        log.info("Successfully sent creation message to kafka, for telegramUserId: {}", telegramUserId);

        List<String> roles = setRoles(saved, telegramUserId);
        return userMapper.toUserRolesDto(saved, roles);
    }

    private void sendAuthenticationMessageToKafka(Long telegramUserId, String telegramUsername,
                                                  String firstName, String lastName, String photoUrl, List<String> roles) {
        kafkaEventProducer.sendUserAuthenticated(
                new UserAuthenticatedEvent(telegramUserId, telegramUsername, firstName, lastName, photoUrl, roles));
        log.info("Successfully sent authentication message to kafka, for telegramUserId: {}", telegramUserId);
    }

    private List<String> setRoles(User user, Long telegramUserId) {
        if (adminsIds.contains(telegramUserId)) {
            userRoleRepository.insertUserRole(user.getId(), List.of(Role.ADMIN.getRoleId(), Role.STUDENT.getRoleId()));
            return List.of(Role.ADMIN.name(), Role.STUDENT.name());
        } else {
            userRoleRepository.insertUserRole(user.getId(), List.of(Role.STUDENT.getRoleId()));
            return List.of(Role.STUDENT.name());
        }
    }
}
