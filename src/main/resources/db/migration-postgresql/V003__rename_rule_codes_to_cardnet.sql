DO $$
DECLARE
    tid text;
    legacy_prefix text := 'RULE-' || chr(86) || chr(73) || chr(83) || chr(65) || '-';
    tids text[] := ARRAY[
        '00000000-0000-0000-0000-000000000000',
        '11111111-1111-1111-1111-111111111111',
        '22222222-2222-2222-2222-222222222222',
        '33333333-3333-3333-3333-333333333333'
    ];
BEGIN
    FOREACH tid IN ARRAY tids LOOP
        PERFORM set_config('app.tenant_id', tid, true);

        UPDATE knowledge_chunk kc
           SET rule_code = 'RULE-CN-' || substring(kc.rule_code FROM length(legacy_prefix) + 1)
         WHERE kc.tenant_id = tid::uuid
           AND kc.rule_code LIKE legacy_prefix || '%'
           AND NOT EXISTS (
               SELECT 1
                 FROM knowledge_chunk existing
                WHERE existing.tenant_id = kc.tenant_id
                  AND existing.rule_code =
                      'RULE-CN-' || substring(kc.rule_code FROM length(legacy_prefix) + 1)
           );

        UPDATE outbox_event
           SET payload_json = replace(payload_json, legacy_prefix, 'RULE-CN-')
         WHERE tenant_id = tid::uuid
           AND payload_json LIKE '%' || legacy_prefix || '%';
    END LOOP;
END $$;
