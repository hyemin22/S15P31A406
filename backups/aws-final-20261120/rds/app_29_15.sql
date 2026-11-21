--
-- PostgreSQL database dump
--

\restrict a9y8de2ZxIUeCLamDNFmyPnLscHWBNwSzzyKz26hM76FAHx1BXTk7YGUJWwbQcJ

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
-- Name: app_29_15; Type: DATABASE; Schema: -; Owner: gscode_app_provisioner
--

CREATE DATABASE app_29_15 WITH TEMPLATE = template0 ENCODING = 'UTF8' LOCALE_PROVIDER = libc LOCALE = 'en_US.UTF-8';


ALTER DATABASE app_29_15 OWNER TO gscode_app_provisioner;

\unrestrict a9y8de2ZxIUeCLamDNFmyPnLscHWBNwSzzyKz26hM76FAHx1BXTk7YGUJWwbQcJ
\connect app_29_15
\restrict a9y8de2ZxIUeCLamDNFmyPnLscHWBNwSzzyKz26hM76FAHx1BXTk7YGUJWwbQcJ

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
-- Name: public; Type: SCHEMA; Schema: -; Owner: app-29.prod-admin
--

-- *not* creating schema, since initdb creates it


ALTER SCHEMA public OWNER TO "app-29.prod-admin";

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
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: app-29.prod-admin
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


ALTER TABLE public.flyway_schema_history OWNER TO "app-29.prod-admin";

--
-- Name: source_check; Type: TABLE; Schema: public; Owner: app-29.prod-admin
--

CREATE TABLE public.source_check (
    id bigint NOT NULL,
    checked_at timestamp with time zone DEFAULT now() NOT NULL,
    pod text NOT NULL,
    stations_mode text NOT NULL,
    stations_elapsed_ms bigint,
    sales_mode text NOT NULL,
    sales_elapsed_ms bigint,
    prices_mode text NOT NULL,
    prices_elapsed_ms bigint
);


ALTER TABLE public.source_check OWNER TO "app-29.prod-admin";

--
-- Name: source_check_id_seq; Type: SEQUENCE; Schema: public; Owner: app-29.prod-admin
--

CREATE SEQUENCE public.source_check_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


ALTER SEQUENCE public.source_check_id_seq OWNER TO "app-29.prod-admin";

--
-- Name: source_check_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: app-29.prod-admin
--

ALTER SEQUENCE public.source_check_id_seq OWNED BY public.source_check.id;


--
-- Name: source_check id; Type: DEFAULT; Schema: public; Owner: app-29.prod-admin
--

ALTER TABLE ONLY public.source_check ALTER COLUMN id SET DEFAULT nextval('public.source_check_id_seq'::regclass);


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: app-29.prod-admin
--

COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;
1	1	create source check	SQL	V1__create_source_check.sql	511091982	app-29.prod-admin	2026-11-05 05:37:06.788129	44	t
\.


--
-- Data for Name: source_check; Type: TABLE DATA; Schema: public; Owner: app-29.prod-admin
--

COPY public.source_check (id, checked_at, pod, stations_mode, stations_elapsed_ms, sales_mode, sales_elapsed_ms, prices_mode, prices_elapsed_ms) FROM stdin;
1	2026-11-05 06:50:35.145884+00	station-insight-29-r107dc784f4-7cc87cffc5-c4f54	LIVE	792	LIVE	5970	LIVE	6294
2	2026-11-05 06:55:42.584419+00	station-insight-29-r107dc784f4-7cc87cffc5-c4f54	LIVE	10	LIVE	958	LIVE	847
3	2026-11-09 06:36:33.859578+00	station-insight-29-r107dc784f4-7cc87cffc5-c4f54	LIVE	381	LIVE	1512	LIVE	781
4	2026-11-09 07:28:53.222955+00	station-insight-29-r107dc784f4-7cc87cffc5-c4f54	LIVE	125	LIVE	872	LIVE	849
5	2026-11-10 08:21:59.63916+00	station-insight-29-r107dc784f4-7cc87cffc5-lv7wn	LIVE	2521	LIVE	6113	LIVE	6285
6	2026-11-12 06:11:05.2094+00	station-insight-29-r107dc784f4-7cc87cffc5-lv7wn	LIVE	227	LIVE	1057	LIVE	870
7	2026-11-17 06:16:51.347849+00	station-insight-29-r107dc784f4-7cc87cffc5-lv7wn	LIVE	64	LIVE	1362	LIVE	683
8	2026-11-19 18:40:01.098271+00	station-insight-29-r107dc784f4-7cc87cffc5-lv7wn	LIVE	194	LIVE	926	LIVE	732
9	2026-11-19 18:46:50.005956+00	station-insight-29-r107dc784f4-7cc87cffc5-lv7wn	LIVE	51	LIVE	1296	LIVE	424
\.


--
-- Name: source_check_id_seq; Type: SEQUENCE SET; Schema: public; Owner: app-29.prod-admin
--

SELECT pg_catalog.setval('public.source_check_id_seq', 9, true);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: app-29.prod-admin
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: source_check source_check_pkey; Type: CONSTRAINT; Schema: public; Owner: app-29.prod-admin
--

ALTER TABLE ONLY public.source_check
    ADD CONSTRAINT source_check_pkey PRIMARY KEY (id);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: app-29.prod-admin
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: source_check_checked_at_idx; Type: INDEX; Schema: public; Owner: app-29.prod-admin
--

CREATE INDEX source_check_checked_at_idx ON public.source_check USING btree (checked_at DESC);


--
-- Name: flyway_schema_history gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-29.prod-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.flyway_schema_history FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: source_check gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-29.prod-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.source_check FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: DATABASE app_29_15; Type: ACL; Schema: -; Owner: gscode_app_provisioner
--

REVOKE CONNECT,TEMPORARY ON DATABASE app_29_15 FROM PUBLIC;
GRANT ALL ON DATABASE app_29_15 TO "app-29.prod-admin";
GRANT CONNECT ON DATABASE app_29_15 TO "app-29.prod-rw";


--
-- Name: SCHEMA gscode_guard; Type: ACL; Schema: -; Owner: gscode_app_provisioner
--

GRANT USAGE ON SCHEMA gscode_guard TO "app-29.prod-admin";


--
-- Name: FUNCTION check_size(); Type: ACL; Schema: gscode_guard; Owner: gscode_app_provisioner
--

REVOKE ALL ON FUNCTION gscode_guard.check_size() FROM PUBLIC;
GRANT ALL ON FUNCTION gscode_guard.check_size() TO "app-29.prod-admin";


--
-- Name: TABLE flyway_schema_history; Type: ACL; Schema: public; Owner: app-29.prod-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.flyway_schema_history TO "app-29.prod-write";
GRANT SELECT ON TABLE public.flyway_schema_history TO "app-29.prod-rw";


--
-- Name: TABLE source_check; Type: ACL; Schema: public; Owner: app-29.prod-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.source_check TO "app-29.prod-write";
GRANT SELECT ON TABLE public.source_check TO "app-29.prod-rw";


--
-- Name: SEQUENCE source_check_id_seq; Type: ACL; Schema: public; Owner: app-29.prod-admin
--

GRANT SELECT,USAGE ON SEQUENCE public.source_check_id_seq TO "app-29.prod-write";


--
-- Name: DEFAULT PRIVILEGES FOR SEQUENCES; Type: DEFAULT ACL; Schema: public; Owner: app-29.prod-admin
--

ALTER DEFAULT PRIVILEGES FOR ROLE "app-29.prod-admin" IN SCHEMA public GRANT SELECT,USAGE ON SEQUENCES TO "app-29.prod-write";


--
-- Name: DEFAULT PRIVILEGES FOR TABLES; Type: DEFAULT ACL; Schema: public; Owner: app-29.prod-admin
--

ALTER DEFAULT PRIVILEGES FOR ROLE "app-29.prod-admin" IN SCHEMA public GRANT INSERT,DELETE,UPDATE ON TABLES TO "app-29.prod-write";
ALTER DEFAULT PRIVILEGES FOR ROLE "app-29.prod-admin" IN SCHEMA public GRANT SELECT ON TABLES TO "app-29.prod-rw";


--
-- PostgreSQL database dump complete
--

\unrestrict a9y8de2ZxIUeCLamDNFmyPnLscHWBNwSzzyKz26hM76FAHx1BXTk7YGUJWwbQcJ

