-- F-07: DeepSeek has one canonical configuration record:
-- platform_integration_settings. Copy legacy SokoMind values where the canonical
-- column is empty, preferring existing canonical values on a conflict, then drop
-- the four duplicate columns. SokoMind's admin/runtime paths now use the
-- PlatformIntegrationSettingsService (the DTO shape stays unchanged).
UPDATE platform_integration_settings i
   SET deepseek_api_key_enc = COALESCE(
           i.deepseek_api_key_enc,
           (SELECT s.deepseek_api_key_enc FROM platform_sokomind_settings s
             WHERE s.id = '00000000-0000-0000-0000-000000000001' LIMIT 1)),
       deepseek_host = COALESCE(
           i.deepseek_host,
           (SELECT s.deepseek_host FROM platform_sokomind_settings s
             WHERE s.id = '00000000-0000-0000-0000-000000000001' LIMIT 1)),
       deepseek_url = COALESCE(
           i.deepseek_url,
           (SELECT s.deepseek_base_url FROM platform_sokomind_settings s
             WHERE s.id = '00000000-0000-0000-0000-000000000001' LIMIT 1)),
       deepseek_model = COALESCE(
           i.deepseek_model,
           (SELECT s.deepseek_model FROM platform_sokomind_settings s
             WHERE s.id = '00000000-0000-0000-0000-000000000001' LIMIT 1))
 WHERE i.id = '00000000-0000-0000-0000-000000000001';

ALTER TABLE platform_sokomind_settings
  DROP COLUMN deepseek_api_key_enc,
  DROP COLUMN deepseek_base_url,
  DROP COLUMN deepseek_host,
  DROP COLUMN deepseek_model;
