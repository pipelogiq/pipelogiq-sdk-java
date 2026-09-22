# AMQP worker

Artifact: `com.pipelogiq:pipelogiq-sdk-amqp:0.5.0`. The default [`pipelogiq-sdk`](../sdk-runtime/README.md) dependency already includes it. Select `transport: amqp` in the same [configuration](../docs/configuration.md); keep stage classes and producer code unchanged. Both the HTTP control plane and RabbitMQ must be reachable.

`io.pipelogiq.sdk.amqp.AmqpPipelineRunner` shares handler registration, context patches, tracing, execution leases, timeout classification, and graceful cancellation with the HTTP worker. See [worker lifecycle](../sdk-http/README.md).

The runner obtains broker and queue configuration from `/workers/bootstrap`; `rabbitMqUrl` can override the connection address for local/container networking. Following the .NET/control-plane convention, a URL ending in a lone `/` selects the default `/` virtual host. Encoded and custom virtual hosts retain their meaning.

Queues are server-owned by default. The worker probes existing queues and waits for missing handler queues, which may be created only when the first pipeline is dispatched. Readiness means the broker/control-plane connection works; heartbeat metadata reports missing subscriptions and the worker is degraded until they appear. `clientOwnedTopology(true)` explicitly permits durable queue creation using the server-compatible retry queue arguments. Declaration conflicts fail configuration instead of repeatedly changing topology.

Results are persistent publications with `mandatory=true` and publisher confirmations. An unroutable return or failed confirmation prevents acknowledgement of the source delivery. When enabled by the server, retry deliveries use the configured `.dlq` queue and preserve message identity, headers, and content type; a failed retry publication retains the original delivery. RabbitMQ channel access is serialized where required.

Broker disconnects restart bootstrap and rebuild subscriptions with current configuration. Heartbeats include connection state, queue coverage, lag, CPU/memory, and execution counters. Historical unleased stage deliveries remain readable, with a terminal-state guard; new executions use the fenced lease protocol. Delivery is at least once: deduplicate external side effects with a stable business-action key or pipeline/stage identity appropriate to that action. An execution ID changes across retries and cannot alone deduplicate them. Pipeline creation idempotency is separate from side-effect idempotency.

See [worker lifecycle and DI](../docs/workers.md), [typed pipelines](../docs/workflows.md), and [troubleshooting degraded subscriptions](../docs/troubleshooting.md). The `PIPELOGIQ_RABBITMQ_URL` override is intended for network-layout differences, not a requirement for normal bootstrap.
