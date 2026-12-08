package io.github.yahiasherif002.cited;

import io.quarkus.arc.profile.IfBuildProfile;
import io.smallrye.jwt.build.Jwt;
import jakarta.annotation.security.PermitAll;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.time.Duration;
import java.util.Set;

@Path("/dev/token")
@IfBuildProfile("dev")
@PermitAll
public class DevTokens {

    static final String WORKSPACE = "00000000-0000-0000-0000-000000000001";

    @GET
    @Produces(MediaType.TEXT_PLAIN)
    public String token(@QueryParam("role") @DefaultValue("editor") String role) {
        if (!Set.of("viewer", "editor").contains(role)) {
            throw new BadRequestException("role must be viewer or editor");
        }
        return Jwt.claims()
                .issuer("cited")
                .upn(role + "@dev.local")
                .groups(role)
                .claim("workspace", WORKSPACE)
                .expiresIn(Duration.ofHours(8))
                .sign();
    }
}
