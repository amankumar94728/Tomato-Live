package com.tomato.live.auth;

import com.tomato.live.common.TomatoProperties;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class TokenService {
    private final JwtEncoder encoder;
    private final TomatoProperties props;

    public TokenService(JwtEncoder encoder, TomatoProperties props) {
        this.encoder = encoder;
        this.props = props;
    }

    public String issue(UUID id, Role role) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("tomato-live").subject(id.toString())
                .issuedAt(now).expiresAt(now.plus(props.tokenTtl())).claim("role", role.name()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
