# Deployment Comparison: Local, VM, and Managed Containers

## Summary

PayLink uses Java 21, Spring Boot, PostgreSQL 16, and Apache Kafka 3.9.0.
The existing [Docker Compose stack](../docker-compose.yml) and two production
options are compared below:

| Dimension | Local Docker Compose | Cloud VM: EC2/Azure VM | Managed Containers: ECS Fargate/Cloud Run |
|---|---|---|---|
| **Best fit** | Development, CI, demos, and integration tests. | Small production/pilot using familiar VM operations. | Elastic production with minimal host operations. |
| **Cost** | Lowest cash cost: uses an existing Docker host, CPU, disk, and power; no cloud scaling charge. | VM, storage, backup, network, and load-balancer charges continue even at low utilization. Managed PostgreSQL/Kafka add more cost. | CPU, memory/request usage, storage, load balancing, logs, PostgreSQL, and Kafka remain usage or capacity charges; Cloud Run may scale to zero. |
| **Scaling** | Manual container recreation only. No autoscaler or HA; PostgreSQL and single-node Kafka remain bottlenecks. | Vertical resize or reboot; horizontal scaling needs a load balancer, replicas, health checks, and autoscaling. Resizing data services still requires explicit capacity planning. | Native CPU/concurrency-based horizontal scaling and rolling revisions. Data services and downstream billers still need separate capacity and HA. |
| **Risk** | Host, volume, and secret loss; one-node Kafka (`replication-factor=1`); development defaults; no AZ resilience. Suitable for the current health-check and `:previous` image rollback workflow, not production HA. | OS patch drift, SSH exposure, disk exhaustion, runtime/host failures, manual deployment, and AZ loss unless HA is separately designed. | IAM or secret misconfiguration, cold starts, startup races, database connection spikes, and autoscaling limits. Fewer host risks, but platform and dependency configuration is critical. |

## PayLink Implications

Mock billers are test support, not production services. PostgreSQL needs
backups, encryption, connection pooling, migration ownership, and managed or
separate HA capacity. Kafka needs multi-broker replication, monitoring, DLQ alerting, and replay-safe consumers instead of the local single-node broker.

At 100 payments/second, app replicas, database connections, Kafka producers, and external biller limits must scale together. Managed container autoscaling alone does not prevent database saturation or biller timeout cascades.

**Recommended controls:** immutable container images; private networking;
secrets manager; load balancer and health probes; centralized logs/metrics;
tested rollbacks; and a production migration strategy. For data services,
prefer managed PostgreSQL and replicated Kafka over hosting them on an app VM
or alongside mock containers.

**Recommendation:** Retain Docker Compose for development and CI. Choose ECS
Fargate or Cloud Run for production because it separates application scaling
and rolling replacement from VM administration. Use a Cloud VM as a fallback
for a small pilot where the team accepts patching and HA operations.
