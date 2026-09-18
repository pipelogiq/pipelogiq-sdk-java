# AMQP worker

`io.pipelogiq.sdk.amqp.AmqpPipelineRunner` shares handler registration, context patches, tracing, execution leases, timeout classification, and graceful cancellation with the HTTP worker. See [worker lifecycle](../sdk-http/README.md).

The runner obtains broker and queue configuration from `/workers/bootstrap`; `rabbitMqUrl` can override the connection address for local/container networking. Following the .NET/control-plane convention, a URL ending in a lone `/` selects the default `/` virtual host. Encoded and custom virtual hosts retain their meaning.

Queues are server-owned by default. The worker probes existing queues and waits for missing handler queues, which may be created only when the first pipeline is dispatched. Readiness means the broker/control-plane connection works; heartbeat metadata reports missing subscriptions and the worker is degraded until they appear. `clientOwnedTopology(true)` explicitly permits durable queue creation using the server-compatible retry queue arguments. Declaration conflicts fail configuration instead of repeatedly changing topology.

Results are persistent publications with `mandatory=true` and publisher confirmations. An unroutable return or failed confirmation prevents acknowledgement of the source delivery. When enabled by the server, retry deliveries use the configured `.dlq` queue and preserve message identity, headers, and content type; a failed retry publication retains the original delivery. RabbitMQ channel access is serialized where required.

Broker disconnects restart bootstrap and rebuild subscriptions with current configuration. Heartbeats include connection state, queue coverage, lag, CPU/memory, and execution counters. Historical unleased stage deliveries remain readable, with a terminal-state guard; new executions use the fenced lease protocol. Delivery is at least once: external side effects should use the execution or pipeline idempotency key.
