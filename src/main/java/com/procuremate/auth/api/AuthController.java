package com.procuremate.auth.api;

import com.procuremate.common.api.Result;
import com.procuremate.common.audit.Audit;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.common.security.AuthPrincipal;
import com.procuremate.common.security.JwtService;
import com.procuremate.mdm.domain.MdmUser;
import com.procuremate.mdm.infra.MdmUserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 认证接口。契约见 docs/03 第 3.3 节。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final MdmUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthController(MdmUserRepository userRepository,
                          PasswordEncoder passwordEncoder,
                          JwtService jwtService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    public record UserView(Long id, String username, String realName, String role,
                           String deptCode, List<String> visibleCategories) {
    }

    public record LoginResponse(String token, long expiresIn, UserView user) {
    }

    @PostMapping("/login")
    @Audit(action = "AUTH_LOGIN", entityType = "USER", entityId = "#result.data().user().id()")
    public Result<LoginResponse> login(@RequestBody @Valid LoginRequest request) {
        MdmUser user = userRepository.findByUsername(request.username())
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED, "用户名或密码错误", null));

        if (Boolean.FALSE.equals(user.getIsEnabled())
                || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "用户名或密码错误", null);
        }

        AuthPrincipal principal = new AuthPrincipal(
                user.getId(), user.getUsername(), user.getRole(), user.getDeptCode(),
                user.getVisibleCategories());
        String token = jwtService.issue(principal);
        return Result.ok(new LoginResponse(token, jwtService.expireSeconds(), toView(user)));
    }

    @GetMapping("/me")
    public Result<UserView> me(@AuthenticationPrincipal AuthPrincipal principal) {
        MdmUser user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED));
        return Result.ok(toView(user));
    }

    private UserView toView(MdmUser user) {
        return new UserView(user.getId(), user.getUsername(), user.getRealName(),
                user.getRole(), user.getDeptCode(),
                user.getVisibleCategories() == null ? List.of() : user.getVisibleCategories());
    }
}
