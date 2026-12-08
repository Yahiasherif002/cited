package io.github.yahiasherif002.cited;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import dev.langchain4j.data.message.AiMessage;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(PostgresResource.class)
class ApiTest {

    @Test
    void aRequestWithoutAValidTokenIsRejected() {
        given().get("/search?q=leave").then().statusCode(401);
        given().auth().oauth2("not-a-token").get("/search?q=leave").then().statusCode(401);
    }

    @Test
    void onlyAnEditorAddsDocumentsOrDecidesProposals() {
        UUID workspace = PostgresResource.workspace("roles");
        String viewer = PostgresResource.token(workspace, "viewer");
        String editor = PostgresResource.token(workspace, "editor");
        Map<String, String> document = Map.of("title", "Leave policy", "text", "Employees get 21 days of annual leave.");

        given().auth().oauth2(viewer).contentType(ContentType.JSON).body(document)
                .post("/documents").then().statusCode(403);
        given().auth().oauth2(viewer).post("/proposals/" + UUID.randomUUID() + "/confirm").then().statusCode(403);
        given().auth().oauth2(editor).post("/proposals/" + UUID.randomUUID() + "/confirm").then().statusCode(404);
        given().auth().oauth2(editor).contentType(ContentType.JSON).body(Map.of("title", " ", "text", "x"))
                .post("/documents").then().statusCode(400);
        given().auth().oauth2(editor).contentType(ContentType.JSON).body(document)
                .post("/documents").then().statusCode(201).body("chunks", equalTo(1)).body("id", notNullValue());
    }

    @Test
    void searchReturnsOnlyTheCallersWorkspace() {
        UUID mine = PostgresResource.workspace("mine");
        UUID theirs = PostgresResource.workspace("theirs");
        given().auth().oauth2(PostgresResource.token(mine, "editor")).contentType(ContentType.JSON)
                .body(Map.of("title", "Leave policy", "text", "Employees get 21 days of annual leave."))
                .post("/documents").then().statusCode(201);

        given().auth().oauth2(PostgresResource.token(mine, "viewer")).get("/search?q=annual leave&mode=text")
                .then().statusCode(200).body("", hasSize(1)).body("[0].title", equalTo("Leave policy"));
        given().auth().oauth2(PostgresResource.token(theirs, "viewer")).get("/search?q=annual leave")
                .then().statusCode(200).body("", hasSize(0));
        given().auth().oauth2(PostgresResource.token(mine, "viewer")).get("/search?q=leave&mode=fuzzy")
                .then().statusCode(400);
        given().auth().oauth2(PostgresResource.token(mine, "viewer")).get("/search?q=leave&limit=500")
                .then().statusCode(400);
    }

    @Test
    void anAnswerLeavesATraceThatOnlyItsWorkspaceReads() {
        UUID mine = PostgresResource.workspace("mine");
        UUID theirs = PostgresResource.workspace("theirs");
        ScriptedChatModel.script = request -> AiMessage.from("I do not know.");

        String trace = given().auth().oauth2(PostgresResource.token(mine, "viewer")).contentType(ContentType.JSON)
                .body(Map.of("question", "How much leave do I get?"))
                .post("/ask").then().statusCode(200).body("grounded", equalTo(false)).extract().path("traceId");

        given().auth().oauth2(PostgresResource.token(mine, "viewer")).get("/traces/" + trace)
                .then().statusCode(200).body("question", equalTo("How much leave do I get?"));
        given().auth().oauth2(PostgresResource.token(theirs, "viewer")).get("/traces/" + trace)
                .then().statusCode(404);
    }
}
