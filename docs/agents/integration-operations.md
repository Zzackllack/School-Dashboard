# Operating the school dashboard integrations

DSBmobile supplies the substitution plan. The iCalendar feed supplies upcoming events. The dashboard fetches each source independently on startup and every five minutes. It keeps the last validated response in the existing database cache. The substitution tile marks a failed or overdue refresh, and the calendar stops displaying expired events even during an outage.

## Set up the admin screen

1. Keep the existing `DSB_USERNAME`, `DSB_PASSWORD`, and `CALENDAR_ICS_URL` during the initial rollout. They remain the active configuration until someone saves a verified web override. Complete the V15 upgrade on all backend replicas before enabling web writes.
2. Generate a 32-byte key with `openssl rand -base64 32`. Put the value in Coolify as the backend runtime secret `INTEGRATIONS_ENCRYPTION_KEY`. Store a recoverable copy in the school's password manager, separately from database backups. Use the same key on every backend replica.
3. To enable calendar edits, set `INTEGRATIONS_CALENDAR_ALLOWED_HOSTS` to a comma-separated list of exact HTTPS feed hostnames approved by the deployment owner. A browser-managed feed requires standard HTTPS and a public destination. Use a direct feed URL with an export of at most 1 MiB. Redirects are rejected. Restrict backend egress to the approved destinations where networking allows it. The calendar HTTP client rejects private DNS answers when connecting to an approved hostname.
4. Sign in at `/admin/login` and open **Integrationen**. Check both sources and their last successful update. On DSB, check that the plan dates and entries are sensible on both school displays.

The page accepts new credentials or a calendar URL and tests the actual data before applying the change. Invalid credentials, invalid feed data, a stale form, or a failed persistence transaction leave the old configuration and published data intact. The UI shows credential and URL fields only for new entry. Audit records identify the operator and revision. A feed URL can contain a bearer token. Handle it as a secret.

## Give the school its own login

A full admin can manage both integrations. A school account with `ROLE_INTEGRATIONS_ADMIN` can manage integrations and its own password. It has no display enrollment or survey permissions. Provision a separate account using the normal database administration channel after migration V15. For example, on a trusted workstation run `htpasswd -nB -C 12 school-operator` and enter a temporary password at the prompt. Copy only the bcrypt hash from the output, after the first colon. In the production database's `psql` session, use the same username and enter the hash at the prompts.

```sql
\set ON_ERROR_STOP on
\prompt 'Operator username: ' operator_name
\prompt 'Bcrypt hash: ' operator_hash
BEGIN;
WITH new_user AS (
    INSERT INTO app_user (id, username, password_hash, enabled, locked,
                          failed_login_count, created_at, updated_at)
    VALUES (gen_random_uuid()::text, :'operator_name', :'operator_hash',
            TRUE, FALSE, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
    RETURNING id
)
INSERT INTO app_user_role (user_id, role_id)
SELECT new_user.id, (SELECT id FROM app_role WHERE name = 'ROLE_INTEGRATIONS_ADMIN')
FROM new_user;
COMMIT;
\unset operator_hash
\unset operator_name
```

Check that the role insert affected one row. Share the temporary password through the school's secure channel, and have the operator use the account settings on **Integrationen** to change it after signing in. To revoke access, disable that account in `app_user` or remove its scoped role. Existing sessions are checked against the database for integration requests.

## Recover from an outage or rotate the key

- For DSB, use **Jetzt aktualisieren** after resolving an upstream incident. A successful DSB login alone does not count as a successful refresh. The service must fetch a complete usable set of plan pages.
- If a web-managed source breaks, enter a valid replacement or choose **Umgebungswerte wieder aktivieren**. Restore tests the current environment values before removing the override. If the encryption key is lost, restore still works with a valid environment source. A valid new key also allows the operator to replace an unreadable override with fresh values.
- To rotate the key, configure the new current `INTEGRATIONS_ENCRYPTION_KEY` and set `INTEGRATIONS_PREVIOUS_ENCRYPTION_KEY` to the old value on all replicas for the transition. Re-enter and verify each web-managed setting so it is written with the new key. Remove the previous key after both have been verified. Retain the old key in the password manager for as long as backups encrypted with it are retained.
- On a backend rollback to a version predating web management, verify the environment credentials and feed URL first. That version reads those values from the environment. The database backup and corresponding key must be recoverable together when restoring web-managed settings.

See the individual check timestamps in **Integrationen**. A recent successful fetch proves that the provider delivered usable data. The dates shown in the plan indicate which school days that content covers. DSB document downloads use HTTPS on the DSBmobile domain and require a direct response. If DSB moves documents to another exact, verified host, add it to the backend’s `DSB_DETAIL_EXTRA_HOSTS` setting.
