-- The V63 behaviour views without our own accounts: every CI run and store recording signs in to production
-- as somebody@test.vokab.dev and would count as a person.

-- Every event per day and platform: which features are used, and by how many people.
CREATE OR REPLACE VIEW v_event_usage AS
SELECT
    client_timestamp::date   AS day,
    COALESCE(platform, '-')  AS platform,
    event_name,
    COUNT(*)                 AS events,
    COUNT(DISTINCT user_id)  AS users
FROM app_events
WHERE NOT EXISTS (SELECT 1 FROM users t WHERE t.id = app_events.user_id AND t.email LIKE '%@test.vokab.dev')
GROUP BY 1, 2, 3;

-- Which screens are opened.
CREATE OR REPLACE VIEW v_screen_usage AS
SELECT
    client_timestamp::date   AS day,
    COALESCE(platform, '-')  AS platform,
    properties ->> 'screen'  AS screen,
    COUNT(*)                 AS views,
    COUNT(DISTINCT user_id)  AS users
FROM app_events
WHERE event_name = 'screen_view'
  AND NOT EXISTS (SELECT 1 FROM users t WHERE t.id = app_events.user_id AND t.email LIKE '%@test.vokab.dev')
GROUP BY 1, 2, 3;

-- One row per person: how far they got. Average a column per signup_week to see where people stop.
CREATE OR REPLACE VIEW v_user_funnel AS
SELECT
    u.id                                                          AS user_id,
    DATE_TRUNC('week', u.created_at)::date                        AS signup_week,
    MAX(e.platform)                                               AS platform,
    COALESCE(BOOL_OR(e.event_name = 'onboarding_completed'), FALSE)       AS finished_onboarding,
    u.first_word_added_at IS NOT NULL                             AS added_a_word,
    u.first_review_at IS NOT NULL                                 AS reviewed_a_word,
    COUNT(DISTINCT e.client_timestamp::date) FILTER (WHERE e.event_name = 'app_opened') AS days_opened,
    COALESCE(BOOL_OR(e.event_name = 'app_opened'
        AND e.client_timestamp::date BETWEEN u.created_at::date + 1 AND u.created_at::date + 7), FALSE) AS back_in_first_week,
    COALESCE(BOOL_OR(e.event_name = 'subscription_screen_viewed'), FALSE) AS saw_paywall,
    COALESCE(BOOL_OR(e.event_name IN ('trial_started', 'subscription_started', 'subscription_purchase_success')), FALSE) AS subscribed
FROM users u
LEFT JOIN app_events e ON e.user_id = u.id
WHERE u.email NOT LIKE '%@test.vokab.dev'
GROUP BY u.id;
