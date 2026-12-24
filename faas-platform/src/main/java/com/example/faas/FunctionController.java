package com.example.faas;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.faas.FunctionStore.Deployment;
import com.example.faas.FunctionStore.Version;
import com.example.faas.JobStore.Submission;

/** Deploy a function once, then call it many times without compiling it again. */
@RestController
@RequestMapping("/api/v1/functions")
public class FunctionController {

    private static final long MAX_WAIT_MS = 30_000;
    private static final long LOOK_EVERY_MS = 10;

    private final FunctionStore functions;
    private final JobStore jobs;
    private final JobLimits limits;

    public FunctionController(FunctionStore functions, JobStore jobs, JobLimits limits) {
        this.functions = functions;
        this.jobs = jobs;
        this.limits = limits;
    }

    /** Answers 202 while the new version is being built, or 200 if the latest version already has this code. */
    @PostMapping
    public ResponseEntity<Version> deploy(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @RequestBody Map<String, Object> body) {
        if (!(body.get("name") instanceof String name) || !name.matches("[a-z][a-z0-9-]{0,62}")) {
            throw new InvalidJobException("name must be 1 to 63 lower-case letters, digits or dashes, starting with a letter");
        }
        Deployment deployment = functions.deploy(owner, name, limits.checkCode(body.get("code")));
        return ResponseEntity.status(deployment.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create("/api/v1/functions/" + name + "/versions/" + deployment.version().version()))
                .body(deployment.version());
    }

    @GetMapping
    public List<Map<String, Object>> list(@RequestAttribute(ApiKeyCheck.OWNER) String owner) {
        return functions.list(owner);
    }

    @GetMapping("/{name}/versions")
    public ResponseEntity<List<Version>> versions(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @PathVariable String name) {
        List<Version> versions = functions.versions(owner, name);
        return versions.isEmpty() ? ResponseEntity.notFound().build() : ResponseEntity.ok(versions);
    }

    @GetMapping("/{name}/versions/{version}")
    public ResponseEntity<Version> version(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @PathVariable String name, @PathVariable int version) {
        return ResponseEntity.of(functions.find(owner, name, version));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<Void> delete(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @PathVariable String name) {
        return functions.delete(owner, name) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /**
     * Calls the function with the JSON in the body. Answers 200 once the call has ended, with its status and
     * result, or 202 with the job to look up if it is still going after 30 seconds.
     */
    @PostMapping("/{name}/invoke")
    public ResponseEntity<Map<String, Object>> invoke(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @PathVariable String name,
            @RequestBody(required = false) String input,
            @RequestParam(required = false) Integer version,
            @RequestParam(defaultValue = "" + JobLimits.DEFAULT_TIMEOUT_SECONDS) long timeoutSeconds,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) throws InterruptedException {
        Submission call = jobs.call(owner, name, version, limits.checkInput(input == null ? "null" : input),
                limits.checkTimeout(timeoutSeconds), JobLimits.checkKey(idempotencyKey));

        long giveUp = System.nanoTime() + MAX_WAIT_MS * 1_000_000;
        while (!jobs.status(call.jobId()).map(JobStatus::finished).orElse(true) && System.nanoTime() < giveUp) {
            Thread.sleep(LOOK_EVERY_MS);
        }
        Job job = jobs.find(owner, call.jobId()).orElseThrow();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("id", job.id());
        answer.put("version", job.version());
        answer.put("status", job.status());
        if (job.status() == JobStatus.COMPLETED) {
            answer.put("result", Json.parse(job.output()));
        }
        if (job.error() != null) {
            answer.put(job.status() == JobStatus.COMPLETED ? "logs" : "error", job.error());
        }
        return ResponseEntity.status(job.status().finished() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/jobs/" + job.id())).body(answer);
    }
}
