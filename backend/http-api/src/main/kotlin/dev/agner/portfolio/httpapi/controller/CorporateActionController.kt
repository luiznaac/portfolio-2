package dev.agner.portfolio.httpapi.controller

import dev.agner.portfolio.httpapi.import.MovementsParserResolver
import dev.agner.portfolio.usecase.corporateaction.CorporateActionService
import dev.agner.portfolio.usecase.corporateaction.CorporateActionSyncService
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionResolution
import dev.agner.portfolio.usecase.import.MovementsImportService
import dev.agner.portfolio.usecase.import.model.sha256Hex
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import org.springframework.stereotype.Component

// The corporate-action surface: the log (applied events plus the review queue), the Movimentações
// import that feeds it, and the owner's decision on a parked event. A GET never writes; the import
// and the resolve are their own POST routes, and a file that is not a Movimentação export is
// refused with the canonical 400.
@Component
class CorporateActionController(
    private val service: CorporateActionService,
    private val movements: MovementsImportService,
    private val parsers: MovementsParserResolver,
    private val syncService: CorporateActionSyncService,
) : ControllerTemplate {

    override fun routes(): RouteDefinition = {
        route("/corporate-actions") {
            get {
                call.respond(HttpStatusCode.OK, service.fetchAll())
            }

            post("/import") {
                val upload = call.receiveUpload()
                val routing = parsers.parse(upload.fileName, upload.content)
                call.respond(
                    HttpStatusCode.Created,
                    movements.import(upload.fileName, upload.content.sha256Hex(), routing, upload.content),
                )
            }

            // The explicit, one-off brapi sync: the owner runs it, it spends the paid quota and it
            // writes the events, income, raw payload and audit. A missing token or a rejected one
            // fails loudly (502); a per-batch provider failure is reported inside the run.
            get("/sync") {
                val latest = syncService.latest()
                if (latest == null) {
                    call.respond(HttpStatusCode.NoContent)
                } else {
                    call.respond(HttpStatusCode.OK, latest)
                }
            }

            post("/sync") {
                call.respond(HttpStatusCode.OK, syncService.sync())
            }

            // The review decision: the supplied data fills what the export lacked, or acknowledges a
            // kind the engine cannot compute. The response is the event now in the applied history.
            post("/{id}/resolve") {
                val resolution = call.receive<CorporateActionResolution>()
                call.respond(HttpStatusCode.OK, service.resolve(call.requiredInt("id"), resolution))
            }

            // The one-off heal for renames the earlier rule parked only for a missing catalog row. A
            // command, not a read: it re-applies each target-bearing parked rename under the current
            // identity rule with no brapi call, and reports how many healed and how many still lack a
            // target. Surfaced by the acceptance runbook, never run silently.
            post("/resettle-renames") {
                call.respond(HttpStatusCode.OK, service.resettleRenames())
            }
        }
    }
}
