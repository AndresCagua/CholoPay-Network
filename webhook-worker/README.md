# Webhook worker

Worker Docker-only para entregas webhook sintéticas. Reclama filas `webhook_outbox` con `FOR UPDATE SKIP LOCKED`, conserva `lease_token`, aplica timeout/backoff y deja estados observables en PostgreSQL.

El worker no abre HTTP externo real ni mueve dinero. La semántica demostrada es at-least-once; no se afirma exactly-once ni ordering global.
