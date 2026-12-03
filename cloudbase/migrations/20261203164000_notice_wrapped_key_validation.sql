-- Use a byte length check because PostgreSQL caps regex repeat counts at 255.
CREATE TABLE public.grouptime_online_notice_inbox (
    group_id uuid NOT NULL,
    member_id uuid NOT NULL,
    key_tag text NOT NULL CHECK (key_tag ~ '^[a-f0-9]{64}$'),
    wrapped_key text NOT NULL CHECK (octet_length(wrapped_key) = 342 AND wrapped_key ~ '^[A-Za-z0-9_-]+,
    ciphertext text CHECK (ciphertext ~ '^[A-Za-z0-9_-]{54}$'),
    PRIMARY KEY (group_id, member_id),
    FOREIGN KEY (group_id, member_id) REFERENCES public.grouptime_online_ballots(group_id, member_id) ON DELETE CASCADE
);

ALTER TABLE public.grouptime_online_notice_inbox ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.grouptime_online_notice_inbox FROM PUBLIC, anon, authenticated;

),
    ciphertext text CHECK (ciphertext ~ '^[A-Za-z0-9_-]{54}$'),
    PRIMARY KEY (group_id, member_id),
    FOREIGN KEY (group_id, member_id) REFERENCES public.grouptime_online_ballots(group_id, member_id) ON DELETE CASCADE
);

ALTER TABLE public.grouptime_online_notice_inbox ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.grouptime_online_notice_inbox FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION public.grouptime_online_notice(
    p_action text, p_group uuid, p_key text,
    p_member uuid DEFAULT NULL, p_key_tag text DEFAULT NULL,
    p_wrapped_key text DEFAULT NULL, p_messages jsonb DEFAULT NULL
) RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    room public.grouptime_online_groups%ROWTYPE;
    key_hash bytea;
    message jsonb;
    notice_member uuid;
BEGIN
    IF p_group IS NULL OR p_key IS NULL OR p_key !~ '^[A-Za-z0-9_-]{43}$' THEN
        RAISE EXCEPTION 'Invalid request' USING ERRCODE = 'PT400';
    END IF;
    key_hash := sha256(convert_to(p_key, 'UTF8'));

    SELECT * INTO room FROM public.grouptime_online_groups WHERE id = p_group FOR UPDATE;
    IF NOT FOUND OR room.expires_at <= now() THEN
        RAISE EXCEPTION 'Online group unavailable' USING ERRCODE = 'PT410';
    END IF;

    IF p_action = 'read' THEN
        IF NOT EXISTS (
            SELECT 1 FROM public.grouptime_online_ballots
            WHERE group_id = p_group AND member_id = p_member AND member_hash = key_hash
        ) THEN
            RAISE EXCEPTION 'Invalid member key' USING ERRCODE = 'PT403';
        END IF;
        IF p_key_tag IS NULL OR p_key_tag !~ '^[a-f0-9]{64}$'
            OR p_wrapped_key IS NULL OR octet_length(p_wrapped_key) <> 342
            OR p_wrapped_key !~ '^[A-Za-z0-9_-]+ THEN
            RAISE EXCEPTION 'Invalid notice key' USING ERRCODE = 'PT400';
        END IF;

        INSERT INTO public.grouptime_online_notice_inbox AS notice (group_id, member_id, key_tag, wrapped_key)
        VALUES (p_group, p_member, p_key_tag, p_wrapped_key)
        ON CONFLICT (group_id, member_id) DO UPDATE
        SET key_tag = excluded.key_tag, wrapped_key = excluded.wrapped_key, ciphertext = NULL
        WHERE notice.key_tag <> excluded.key_tag;

        RETURN jsonb_build_object('ciphertext', (
            SELECT ciphertext FROM public.grouptime_online_notice_inbox
            WHERE group_id = p_group AND member_id = p_member
        ));
    END IF;

    IF room.owner_hash <> key_hash THEN
        RAISE EXCEPTION 'Organizer key required' USING ERRCODE = 'PT403';
    END IF;

    IF p_action = 'recipients' THEN
        RETURN jsonb_build_object('recipients', coalesce((
            SELECT jsonb_agg(jsonb_build_object('member', member_id, 'key_tag', key_tag, 'wrapped_key', wrapped_key)
                             ORDER BY member_id)
            FROM public.grouptime_online_notice_inbox WHERE group_id = p_group
        ), '[]'::jsonb));
    END IF;

    IF p_action IS DISTINCT FROM 'send' OR jsonb_typeof(p_messages) IS DISTINCT FROM 'array' THEN
        RAISE EXCEPTION 'Invalid notice action' USING ERRCODE = 'PT400';
    END IF;
    IF jsonb_array_length(p_messages) NOT BETWEEN 1 AND 32 THEN
        RAISE EXCEPTION 'Invalid recipient count' USING ERRCODE = 'PT400';
    END IF;

    FOR message IN SELECT value FROM jsonb_array_elements(p_messages) LOOP
        IF coalesce(message->>'member', '') !~ '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$'
            OR coalesce(message->>'key_tag', '') !~ '^[a-f0-9]{64}$'
            OR coalesce(message->>'ciphertext', '') !~ '^[A-Za-z0-9_-]{54}$' THEN
            RAISE EXCEPTION 'Invalid encrypted notice' USING ERRCODE = 'PT400';
        END IF;

        notice_member := (message->>'member')::uuid;
        UPDATE public.grouptime_online_notice_inbox SET ciphertext = message->>'ciphertext'
        WHERE group_id = p_group AND member_id = notice_member AND key_tag = message->>'key_tag';
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Notice recipient changed' USING ERRCODE = 'PT409';
        END IF;
    END LOOP;

    RETURN '{"ok":true}'::jsonb;
END;
$$;
 THEN
            RAISE EXCEPTION 'Invalid notice key' USING ERRCODE = 'PT400';
        END IF;

        INSERT INTO public.grouptime_online_notice_inbox AS notice (group_id, member_id, key_tag, wrapped_key)
        VALUES (p_group, p_member, p_key_tag, p_wrapped_key)
        ON CONFLICT (group_id, member_id) DO UPDATE
        SET key_tag = excluded.key_tag, wrapped_key = excluded.wrapped_key, ciphertext = NULL
        WHERE notice.key_tag <> excluded.key_tag;

        RETURN jsonb_build_object('ciphertext', (
            SELECT ciphertext FROM public.grouptime_online_notice_inbox
            WHERE group_id = p_group AND member_id = p_member
        ));
    END IF;

    IF room.owner_hash <> key_hash THEN
        RAISE EXCEPTION 'Organizer key required' USING ERRCODE = 'PT403';
    END IF;

    IF p_action = 'recipients' THEN
        RETURN jsonb_build_object('recipients', coalesce((
            SELECT jsonb_agg(jsonb_build_object('member', member_id, 'key_tag', key_tag, 'wrapped_key', wrapped_key)
                             ORDER BY member_id)
            FROM public.grouptime_online_notice_inbox WHERE group_id = p_group
        ), '[]'::jsonb));
    END IF;

    IF p_action IS DISTINCT FROM 'send' OR jsonb_typeof(p_messages) IS DISTINCT FROM 'array' THEN
        RAISE EXCEPTION 'Invalid notice action' USING ERRCODE = 'PT400';
    END IF;
    IF jsonb_array_length(p_messages) NOT BETWEEN 1 AND 32 THEN
        RAISE EXCEPTION 'Invalid recipient count' USING ERRCODE = 'PT400';
    END IF;

    FOR message IN SELECT value FROM jsonb_array_elements(p_messages) LOOP
        IF coalesce(message->>'member', '') !~ '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$'
            OR coalesce(message->>'key_tag', '') !~ '^[a-f0-9]{64}$'
            OR coalesce(message->>'ciphertext', '') !~ '^[A-Za-z0-9_-]{54}$' THEN
            RAISE EXCEPTION 'Invalid encrypted notice' USING ERRCODE = 'PT400';
        END IF;

        notice_member := (message->>'member')::uuid;
        UPDATE public.grouptime_online_notice_inbox SET ciphertext = message->>'ciphertext'
        WHERE group_id = p_group AND member_id = notice_member AND key_tag = message->>'key_tag';
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Notice recipient changed' USING ERRCODE = 'PT409';
        END IF;
    END LOOP;

    RETURN '{"ok":true}'::jsonb;
END;
$$;
