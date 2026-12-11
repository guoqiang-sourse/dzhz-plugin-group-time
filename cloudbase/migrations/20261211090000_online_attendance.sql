CREATE TABLE public.grouptime_online_attendance (
    group_id uuid NOT NULL,
    member_id uuid NOT NULL,
    notice_ciphertext text NOT NULL CHECK (notice_ciphertext ~ '^[A-Za-z0-9_-]{54}$'),
    ciphertext text NOT NULL CHECK (ciphertext ~ '^[A-Za-z0-9_-]{39}$'),
    PRIMARY KEY (group_id, member_id),
    FOREIGN KEY (group_id, member_id) REFERENCES public.grouptime_online_notice_inbox(group_id, member_id)
        ON DELETE CASCADE
);

ALTER TABLE public.grouptime_online_attendance ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.grouptime_online_attendance FROM PUBLIC, anon, authenticated;

CREATE FUNCTION public.grouptime_online_attendance(
    p_action text, p_group uuid, p_key text,
    p_member uuid DEFAULT NULL, p_notice text DEFAULT NULL, p_response text DEFAULT NULL
) RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    room public.grouptime_online_groups%ROWTYPE;
    key_hash bytea;
    latest_notice text;
BEGIN
    IF p_group IS NULL OR p_key IS NULL OR p_key !~ '^[A-Za-z0-9_-]{43}$' THEN
        RAISE EXCEPTION 'Invalid request' USING ERRCODE = 'PT400';
    END IF;
    key_hash := sha256(convert_to(p_key, 'UTF8'));

    SELECT * INTO room FROM public.grouptime_online_groups WHERE id = p_group FOR UPDATE;
    IF NOT FOUND OR room.expires_at <= now() THEN
        RAISE EXCEPTION 'Online group unavailable' USING ERRCODE = 'PT410';
    END IF;

    IF p_action = 'list' THEN
        IF room.owner_hash <> key_hash THEN
            RAISE EXCEPTION 'Organizer key required' USING ERRCODE = 'PT403';
        END IF;
        RETURN jsonb_build_object('members', coalesce((
            SELECT jsonb_agg(jsonb_build_object(
                'member', n.member_id, 'key_tag', n.key_tag, 'wrapped_key', n.wrapped_key,
                'notice', n.ciphertext, 'response', a.ciphertext
            ) ORDER BY n.member_id)
            FROM public.grouptime_online_notice_inbox AS n
            LEFT JOIN public.grouptime_online_attendance AS a
                ON a.group_id = n.group_id AND a.member_id = n.member_id AND a.notice_ciphertext = n.ciphertext
            WHERE n.group_id = p_group AND n.ciphertext IS NOT NULL
        ), '[]'::jsonb));
    END IF;

    IF p_action IS DISTINCT FROM 'read' AND p_action IS DISTINCT FROM 'submit' THEN
        RAISE EXCEPTION 'Invalid attendance action' USING ERRCODE = 'PT400';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.grouptime_online_ballots
        WHERE group_id = p_group AND member_id = p_member AND member_hash = key_hash
    ) THEN
        RAISE EXCEPTION 'Invalid member key' USING ERRCODE = 'PT403';
    END IF;
    SELECT ciphertext INTO latest_notice FROM public.grouptime_online_notice_inbox
    WHERE group_id = p_group AND member_id = p_member;
    IF latest_notice IS NULL OR p_notice IS DISTINCT FROM latest_notice THEN
        RAISE EXCEPTION 'Meeting notice changed' USING ERRCODE = 'PT409';
    END IF;

    IF p_action = 'submit' THEN
        IF p_response IS NULL OR p_response !~ '^[A-Za-z0-9_-]{39}$' THEN
            RAISE EXCEPTION 'Invalid encrypted response' USING ERRCODE = 'PT400';
        END IF;
        INSERT INTO public.grouptime_online_attendance (group_id, member_id, notice_ciphertext, ciphertext)
        VALUES (p_group, p_member, latest_notice, p_response)
        ON CONFLICT (group_id, member_id) DO UPDATE
            SET notice_ciphertext = excluded.notice_ciphertext, ciphertext = excluded.ciphertext;
        RETURN '{"ok":true}'::jsonb;
    END IF;

    RETURN jsonb_build_object('response', (
        SELECT ciphertext FROM public.grouptime_online_attendance
        WHERE group_id = p_group AND member_id = p_member AND notice_ciphertext = latest_notice
    ));
END;
$$;

REVOKE ALL ON FUNCTION public.grouptime_online_attendance(text, uuid, text, uuid, text, text)
FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.grouptime_online_attendance(text, uuid, text, uuid, text, text) TO anon;
