package io.github.yahiasherif002.cited;

import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.json.JsonString;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.eclipse.microprofile.jwt.JsonWebToken;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"viewer", "editor"})
public class Api {

    static final int MAX_TITLE = 200;
    static final int MAX_TEXT = 200_000;
    static final int MAX_QUESTION = 500;
    static final int MAX_RESULTS = 50;

    public record NewDocument(String title, String text) {}

    public record Question(String question) {}

    @Inject
    JsonWebToken token;

    @Inject
    Library library;

    @Inject
    Search search;

    @Inject
    Assistant assistant;

    @POST
    @Path("documents")
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed("editor")
    public Response addDocument(NewDocument document) {
        if (document == null || blank(document.title()) || blank(document.text())) {
            throw new BadRequestException("A document needs a title and text");
        }
        if (document.title().length() > MAX_TITLE || document.text().length() > MAX_TEXT) {
            throw new BadRequestException("The title or the text is too long");
        }
        return Response.status(Response.Status.CREATED)
                .entity(library.add(workspace(), document.title().strip(), document.text()))
                .build();
    }

    @GET
    @Path("search")
    public List<Search.Hit> search(
            @QueryParam("q") String query,
            @QueryParam("mode") @DefaultValue("hybrid") String mode,
            @QueryParam("limit") @DefaultValue("10") int limit) {
        if (blank(query) || query.length() > MAX_QUESTION || limit < 1 || limit > MAX_RESULTS) {
            throw new BadRequestException("q must be 1 to 500 characters and limit 1 to 50");
        }
        Search.Mode parsed;
        try {
            parsed = Search.Mode.valueOf(mode.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new BadRequestException("mode must be text, vector or hybrid");
        }
        return search.search(workspace(), query, parsed, limit);
    }

    @POST
    @Path("ask")
    @Consumes(MediaType.APPLICATION_JSON)
    public Assistant.Answer ask(Question question) {
        if (question == null || blank(question.question()) || question.question().length() > MAX_QUESTION) {
            throw new BadRequestException("question must be 1 to 500 characters");
        }
        if (!assistant.available()) {
            throw new ServiceUnavailableException("No chat model is configured");
        }
        return assistant.ask(workspace(), token.getName(), question.question());
    }

    @GET
    @Path("proposals")
    public List<Assistant.Proposal> proposals() {
        return assistant.pending(workspace());
    }

    @POST
    @Path("proposals/{id}/confirm")
    @RolesAllowed("editor")
    public void confirm(@PathParam("id") UUID id) {
        decide(id, true);
    }

    @POST
    @Path("proposals/{id}/reject")
    @RolesAllowed("editor")
    public void reject(@PathParam("id") UUID id) {
        decide(id, false);
    }

    @GET
    @Path("traces/{id}")
    public String trace(@PathParam("id") UUID id) {
        return assistant.trace(workspace(), id).orElseThrow(NotFoundException::new);
    }

    private void decide(UUID id, boolean confirm) {
        if (!assistant.decide(workspace(), token.getName(), id, confirm)) {
            throw new NotFoundException();
        }
    }

    private UUID workspace() {
        Object claim = token.getClaim("workspace");
        try {
            return UUID.fromString(claim instanceof JsonString text ? text.getString() : String.valueOf(claim));
        } catch (IllegalArgumentException missing) {
            throw new ForbiddenException("The token names no workspace");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
