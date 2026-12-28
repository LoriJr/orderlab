-- Variante C: o notification-service so le e atualiza as tarefas de notificacao.
-- O usuario e criado por docker/postgres/init/02-create-notification-user.sh.
-- Sem ele (Variantes A e B, testes), a migration nao faz nada.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'notification_service') THEN
    GRANT USAGE ON SCHEMA public TO notification_service;
    GRANT SELECT, UPDATE ON notification_tasks TO notification_service;
  END IF;
END $$;
