CREATE TABLE public.grouptime_online_groups (
    id uuid PRIMARY KEY,
    owner_hash bytea NOT NULL,
    invite_hash bytea NOT NULL,
    expires_at timestamptz NOT NULL DEFAULT (now() + interval '30 days')
);

CREATE INDEX grouptime_online_expiry ON public.grouptime_online_groups (expires_at);

CREATE TABLE public.grouptime_online_ballots (
    group_id uuid NOT NULL REFERENCES public.grouptime_online_groups(id) ON DELETE CASCADE,
    member_id uuid NOT NULL,
    member_hash bytea NOT NULL,
    ciphertext text NOT NULL CHECK (octet_length(ciphertext) BETWEEN 1 AND 4096),
    PRIMARY KEY (group_id, member_id)
);

ALTER TABLE public.grouptime_online_groups ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.grouptime_online_ballots ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.grouptime_online_groups, public.grouptime_online_ballots FROM PUBLIC, anon, authenticated;

CREATE FUNCTION public.grouptime_online(
    p_action text, p_group uuid, p_key text,
    p_invite text DEFAULT NULL, p_member uuid DEFAULT NULL,
    p_member_key text DEFAULT NULL, p_ciphertext text DEFAULT NULL
) RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    room public.grouptime_online_groups%ROWTYPE;
    key_hash bytea;
    member_hash bytea;
    previous_hash bytea;
BEGIN
    IF p_group IS NULL OR p_key IS NULL OR p_key !~ '^[A-Za-z0-9_-]{43}$' THEN
        RAISE EXCEPTION 'Invalid request' USING ERRCODE = 'PT400';
    END IF;
    key_hash := sha256(convert_to(p_key, 'UTF8'));

    IF p_action = 'create' THEN
        IF p_invite IS NULL OR p_invite !~ '^[A-Za-z0-9_-]{43}$' OR p_invite = p_key THEN
            RAISE EXCEPTION 'Invalid invitation' USING ERRCODE = 'PT400';
        END IF;
        PERFORM pg_advisory_xact_lock(198134011, 1);
        DELETE FROM public.grouptime_online_groups WHERE expires_at <= now();
        SELECT * INTO room FROM public.grouptime_online_groups WHERE id = p_group;
        IF FOUND THEN
            IF room.owner_hash <> key_hash OR room.invite_hash <> sha256(convert_to(p_invite, 'UTF8')) THEN
                RAISE EXCEPTION 'Group already exists' USING ERRCODE = 'PT409';
            END IF;
            RETURN '{"ok":true}'::jsonb;
        END IF;
        IF (SELECT count(*) FROM public.grouptime_online_groups) >= 1024 THEN
            RAISE EXCEPTION 'Service capacity reached' USING ERRCODE = 'PT429';
        END IF;
        INSERT INTO public.grouptime_online_groups (id, owner_hash, invite_hash)
        VALUES (p_group, key_hash, sha256(convert_to(p_invite, 'UTF8')));
        RETURN '{"ok":true}'::jsonb;
    END IF;

    SELECT * INTO room FROM public.grouptime_online_groups WHERE id = p_group FOR UPDATE;
    IF NOT FOUND OR room.expires_at <= now() THEN
        RAISE EXCEPTION 'Online group unavailable' USING ERRCODE = 'PT410';
    END IF;

    IF p_action = 'submit' THEN
        IF room.invite_hash <> key_hash THEN
            RAISE EXCEPTION 'Invalid invitation' USING ERRCODE = 'PT403';
        END IF;
        IF p_member IS NULL OR p_member_key IS NULL OR p_member_key !~ '^[A-Za-z0-9_-]{43}$'
            OR p_ciphertext IS NULL OR octet_length(p_ciphertext) <> 3110
            OR p_ciphertext !~ '^[A-Za-z0-9_-]+$' THEN
            RAISE EXCEPTION 'Invalid encrypted ballot' USING ERRCODE = 'PT400';
        END IF;
        member_hash := sha256(convert_to(p_member_key, 'UTF8'));
        SELECT b.member_hash INTO previous_hash FROM public.grouptime_online_ballots b
        WHERE b.group_id = p_group AND b.member_id = p_member;
        IF FOUND THEN
            IF previous_hash <> member_hash THEN
                RAISE EXCEPTION 'Invalid member key' USING ERRCODE = 'PT403';
            END IF;
            UPDATE public.grouptime_online_ballots SET ciphertext = p_ciphertext
            WHERE group_id = p_group AND member_id = p_member;
        ELSE
            IF (SELECT count(*) FROM public.grouptime_online_ballots WHERE group_id = p_group) >= 32 THEN
                RAISE EXCEPTION 'Group is full' USING ERRCODE = 'PT409';
            END IF;
            INSERT INTO public.grouptime_online_ballots (group_id, member_id, member_hash, ciphertext)
            VALUES (p_group, p_member, member_hash, p_ciphertext);
        END IF;
        RETURN '{"ok":true}'::jsonb;
    END IF;

    IF room.owner_hash <> key_hash THEN
        RAISE EXCEPTION 'Organizer key required' USING ERRCODE = 'PT403';
    END IF;
    CASE p_action
        WHEN 'list' THEN
            RETURN jsonb_build_object('ballots', coalesce(
                (SELECT jsonb_agg(jsonb_build_object('member', member_id, 'ciphertext', ciphertext) ORDER BY member_id)
                 FROM public.grouptime_online_ballots WHERE group_id = p_group), '[]'::jsonb));
        WHEN 'remove' THEN
            DELETE FROM public.grouptime_online_ballots WHERE group_id = p_group AND member_id = p_member;
        WHEN 'close' THEN
            DELETE FROM public.grouptime_online_groups WHERE id = p_group;
        ELSE
            RAISE EXCEPTION 'Unknown action' USING ERRCODE = 'PT400';
    END CASE;
    RETURN '{"ok":true}'::jsonb;
END;
$$;

REVOKE ALL ON FUNCTION public.grouptime_online(text, uuid, text, text, uuid, text, text)
FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.grouptime_online(text, uuid, text, text, uuid, text, text) TO anon;
