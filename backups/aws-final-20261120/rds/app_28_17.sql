--
-- PostgreSQL database dump
--

\restrict TtWl0aiZnkSYBs0DlSESVB7UTE0vp3qbXlGQHdyk5f29BBdMgZcLTHljq9VMMtI

-- Dumped from database version 16.13
-- Dumped by pg_dump version 16.16

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: app_28_17; Type: DATABASE; Schema: -; Owner: gscode_app_provisioner
--

CREATE DATABASE app_28_17 WITH TEMPLATE = template0 ENCODING = 'UTF8' LOCALE_PROVIDER = libc LOCALE = 'en_US.UTF-8';


ALTER DATABASE app_28_17 OWNER TO gscode_app_provisioner;

\unrestrict TtWl0aiZnkSYBs0DlSESVB7UTE0vp3qbXlGQHdyk5f29BBdMgZcLTHljq9VMMtI
\connect app_28_17
\restrict TtWl0aiZnkSYBs0DlSESVB7UTE0vp3qbXlGQHdyk5f29BBdMgZcLTHljq9VMMtI

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: gscode_guard; Type: SCHEMA; Schema: -; Owner: gscode_app_provisioner
--

CREATE SCHEMA gscode_guard;


ALTER SCHEMA gscode_guard OWNER TO gscode_app_provisioner;

--
-- Name: public; Type: SCHEMA; Schema: -; Owner: app-28.dev-admin
--

-- *not* creating schema, since initdb creates it


ALTER SCHEMA public OWNER TO "app-28.dev-admin";

--
-- Name: check_size(); Type: FUNCTION; Schema: gscode_guard; Owner: gscode_app_provisioner
--

CREATE FUNCTION gscode_guard.check_size() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
  IF pg_database_size(current_database()) > 524288000 THEN
    RAISE EXCEPTION 'app database size limit exceeded (%MB)', 500 USING ERRCODE = 'GS001';
  END IF;
  RETURN NULL;
END $$;


ALTER FUNCTION gscode_guard.check_size() OWNER TO gscode_app_provisioner;

SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: app-28.dev-admin
--

CREATE TABLE public.flyway_schema_history (
    installed_rank integer NOT NULL,
    version character varying(50),
    description character varying(200) NOT NULL,
    type character varying(20) NOT NULL,
    script character varying(1000) NOT NULL,
    checksum integer,
    installed_by character varying(100) NOT NULL,
    installed_on timestamp without time zone DEFAULT now() NOT NULL,
    execution_time integer NOT NULL,
    success boolean NOT NULL
);


ALTER TABLE public.flyway_schema_history OWNER TO "app-28.dev-admin";

--
-- Name: meeting_room; Type: TABLE; Schema: public; Owner: app-28.dev-admin
--

CREATE TABLE public.meeting_room (
    id integer NOT NULL,
    name character varying(100) NOT NULL,
    CONSTRAINT meeting_room_id_check CHECK (((id > 0) AND (id < 2147483647)))
);


ALTER TABLE public.meeting_room OWNER TO "app-28.dev-admin";

--
-- Name: reservation; Type: TABLE; Schema: public; Owner: app-28.dev-admin
--

CREATE TABLE public.reservation (
    id bigint NOT NULL,
    room_id integer NOT NULL,
    booking_date date NOT NULL,
    start_time time without time zone NOT NULL,
    end_time time without time zone NOT NULL,
    CONSTRAINT valid_booking_time CHECK ((start_time < end_time))
);


ALTER TABLE public.reservation OWNER TO "app-28.dev-admin";

--
-- Name: reservation_id_seq; Type: SEQUENCE; Schema: public; Owner: app-28.dev-admin
--

ALTER TABLE public.reservation ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.reservation_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: app-28.dev-admin
--

COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;
1	1	create reservations	SQL	V1__create_reservations.sql	2055495144	app-28.dev-admin	2026-11-10 06:46:22.904081	23	t
\.


--
-- Data for Name: meeting_room; Type: TABLE DATA; Schema: public; Owner: app-28.dev-admin
--

COPY public.meeting_room (id, name) FROM stdin;
1	회의실 A (예시)
2	회의실 B (예시)
\.


--
-- Data for Name: reservation; Type: TABLE DATA; Schema: public; Owner: app-28.dev-admin
--

COPY public.reservation (id, room_id, booking_date, start_time, end_time) FROM stdin;
\.


--
-- Name: reservation_id_seq; Type: SEQUENCE SET; Schema: public; Owner: app-28.dev-admin
--

SELECT pg_catalog.setval('public.reservation_id_seq', 1, false);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: app-28.dev-admin
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: meeting_room meeting_room_pkey; Type: CONSTRAINT; Schema: public; Owner: app-28.dev-admin
--

ALTER TABLE ONLY public.meeting_room
    ADD CONSTRAINT meeting_room_pkey PRIMARY KEY (id);


--
-- Name: reservation no_overlapping_reservations; Type: CONSTRAINT; Schema: public; Owner: app-28.dev-admin
--

ALTER TABLE ONLY public.reservation
    ADD CONSTRAINT no_overlapping_reservations EXCLUDE USING gist (int4range(room_id, room_id, '[]'::text) WITH &&, tsrange((booking_date + start_time), (booking_date + end_time), '[)'::text) WITH &&);


--
-- Name: reservation reservation_pkey; Type: CONSTRAINT; Schema: public; Owner: app-28.dev-admin
--

ALTER TABLE ONLY public.reservation
    ADD CONSTRAINT reservation_pkey PRIMARY KEY (id);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: app-28.dev-admin
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: flyway_schema_history gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-28.dev-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.flyway_schema_history FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: meeting_room gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-28.dev-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.meeting_room FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: reservation gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-28.dev-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.reservation FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: reservation reservation_room_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: app-28.dev-admin
--

ALTER TABLE ONLY public.reservation
    ADD CONSTRAINT reservation_room_id_fkey FOREIGN KEY (room_id) REFERENCES public.meeting_room(id);


--
-- Name: DATABASE app_28_17; Type: ACL; Schema: -; Owner: gscode_app_provisioner
--

REVOKE CONNECT,TEMPORARY ON DATABASE app_28_17 FROM PUBLIC;
GRANT ALL ON DATABASE app_28_17 TO "app-28.dev-admin";
GRANT CONNECT ON DATABASE app_28_17 TO "app-28.dev-rw";


--
-- Name: SCHEMA gscode_guard; Type: ACL; Schema: -; Owner: gscode_app_provisioner
--

GRANT USAGE ON SCHEMA gscode_guard TO "app-28.dev-admin";


--
-- Name: FUNCTION check_size(); Type: ACL; Schema: gscode_guard; Owner: gscode_app_provisioner
--

REVOKE ALL ON FUNCTION gscode_guard.check_size() FROM PUBLIC;
GRANT ALL ON FUNCTION gscode_guard.check_size() TO "app-28.dev-admin";


--
-- Name: TABLE flyway_schema_history; Type: ACL; Schema: public; Owner: app-28.dev-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.flyway_schema_history TO "app-28.dev-write";
GRANT SELECT ON TABLE public.flyway_schema_history TO "app-28.dev-rw";


--
-- Name: TABLE meeting_room; Type: ACL; Schema: public; Owner: app-28.dev-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.meeting_room TO "app-28.dev-write";
GRANT SELECT ON TABLE public.meeting_room TO "app-28.dev-rw";


--
-- Name: TABLE reservation; Type: ACL; Schema: public; Owner: app-28.dev-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.reservation TO "app-28.dev-write";
GRANT SELECT ON TABLE public.reservation TO "app-28.dev-rw";


--
-- Name: SEQUENCE reservation_id_seq; Type: ACL; Schema: public; Owner: app-28.dev-admin
--

GRANT SELECT,USAGE ON SEQUENCE public.reservation_id_seq TO "app-28.dev-write";


--
-- Name: DEFAULT PRIVILEGES FOR SEQUENCES; Type: DEFAULT ACL; Schema: public; Owner: app-28.dev-admin
--

ALTER DEFAULT PRIVILEGES FOR ROLE "app-28.dev-admin" IN SCHEMA public GRANT SELECT,USAGE ON SEQUENCES TO "app-28.dev-write";


--
-- Name: DEFAULT PRIVILEGES FOR TABLES; Type: DEFAULT ACL; Schema: public; Owner: app-28.dev-admin
--

ALTER DEFAULT PRIVILEGES FOR ROLE "app-28.dev-admin" IN SCHEMA public GRANT INSERT,DELETE,UPDATE ON TABLES TO "app-28.dev-write";
ALTER DEFAULT PRIVILEGES FOR ROLE "app-28.dev-admin" IN SCHEMA public GRANT SELECT ON TABLES TO "app-28.dev-rw";


--
-- PostgreSQL database dump complete
--

\unrestrict TtWl0aiZnkSYBs0DlSESVB7UTE0vp3qbXlGQHdyk5f29BBdMgZcLTHljq9VMMtI

