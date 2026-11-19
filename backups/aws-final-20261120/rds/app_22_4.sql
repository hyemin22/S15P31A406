--
-- PostgreSQL database dump
--

\restrict JV0IzBsxLEvGdDnaweqahYVcpNLpDAl7IU2fa1JhIFS42RrAgerpAxMahMXNqED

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
-- Name: app_22_4; Type: DATABASE; Schema: -; Owner: gscode_app_provisioner
--

CREATE DATABASE app_22_4 WITH TEMPLATE = template0 ENCODING = 'UTF8' LOCALE_PROVIDER = libc LOCALE = 'en_US.UTF-8';


ALTER DATABASE app_22_4 OWNER TO gscode_app_provisioner;

\unrestrict JV0IzBsxLEvGdDnaweqahYVcpNLpDAl7IU2fa1JhIFS42RrAgerpAxMahMXNqED
\connect app_22_4
\restrict JV0IzBsxLEvGdDnaweqahYVcpNLpDAl7IU2fa1JhIFS42RrAgerpAxMahMXNqED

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
-- Name: public; Type: SCHEMA; Schema: -; Owner: app-22.prod-admin
--

-- *not* creating schema, since initdb creates it


ALTER SCHEMA public OWNER TO "app-22.prod-admin";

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
-- Name: article_favorites; Type: TABLE; Schema: public; Owner: app-22.prod-admin
--

CREATE TABLE public.article_favorites (
    owner_id character varying(200) NOT NULL,
    article_id bigint NOT NULL,
    title character varying(500) NOT NULL,
    source character varying(80) NOT NULL,
    article_url character varying(1000) NOT NULL,
    published_at timestamp with time zone NOT NULL,
    topic character varying(50) NOT NULL,
    saved_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT article_favorites_article_id_check CHECK ((article_id > 0))
);


ALTER TABLE public.article_favorites OWNER TO "app-22.prod-admin";

--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: app-22.prod-admin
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


ALTER TABLE public.flyway_schema_history OWNER TO "app-22.prod-admin";

--
-- Data for Name: article_favorites; Type: TABLE DATA; Schema: public; Owner: app-22.prod-admin
--

COPY public.article_favorites (owner_id, article_id, title, source, article_url, published_at, topic, saved_at) FROM stdin;
8	204619	“GS칼텍스, 품질 혁신·고객 만족 노력 다시 한번 인정 받았다”	에너지데일리	https://www.energydaily.co.kr/news/articleView.html?idxno=204619	2026-11-02 01:08:16+00	정유사	2026-11-02 09:03:33.226713+00
8	204592	광해방지사업 현장 중대재해 예방	에너지데일리	https://www.energydaily.co.kr/news/articleView.html?idxno=204592	2026-10-30 07:32:24+00	석유·자원	2026-11-02 09:06:07.048872+00
8	204536	GS칼텍스재단 ‘GS칼텍스 참사람상’ 시상	에너지데일리	https://www.energydaily.co.kr/news/articleView.html?idxno=204536	2026-10-29 08:01:30+00	정유사	2026-11-02 09:06:08.297686+00
\.


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: app-22.prod-admin
--

COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;
1	1	create article favorites	SQL	V1__create_article_favorites.sql	-2012276427	app-22.prod-admin	2026-11-02 09:01:53.073521	22	t
\.


--
-- Name: article_favorites article_favorites_pkey; Type: CONSTRAINT; Schema: public; Owner: app-22.prod-admin
--

ALTER TABLE ONLY public.article_favorites
    ADD CONSTRAINT article_favorites_pkey PRIMARY KEY (owner_id, article_id);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: app-22.prod-admin
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: article_favorites_saved_idx; Type: INDEX; Schema: public; Owner: app-22.prod-admin
--

CREATE INDEX article_favorites_saved_idx ON public.article_favorites USING btree (owner_id, saved_at DESC);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: app-22.prod-admin
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: article_favorites gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-22.prod-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.article_favorites FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: flyway_schema_history gscode_size_guard; Type: TRIGGER; Schema: public; Owner: app-22.prod-admin
--

CREATE TRIGGER gscode_size_guard AFTER INSERT OR UPDATE ON public.flyway_schema_history FOR EACH STATEMENT EXECUTE FUNCTION gscode_guard.check_size();


--
-- Name: DATABASE app_22_4; Type: ACL; Schema: -; Owner: gscode_app_provisioner
--

REVOKE CONNECT,TEMPORARY ON DATABASE app_22_4 FROM PUBLIC;
GRANT ALL ON DATABASE app_22_4 TO "app-22.prod-admin";
GRANT CONNECT ON DATABASE app_22_4 TO "app-22.prod-rw";


--
-- Name: SCHEMA gscode_guard; Type: ACL; Schema: -; Owner: gscode_app_provisioner
--

GRANT USAGE ON SCHEMA gscode_guard TO "app-22.prod-admin";


--
-- Name: FUNCTION check_size(); Type: ACL; Schema: gscode_guard; Owner: gscode_app_provisioner
--

REVOKE ALL ON FUNCTION gscode_guard.check_size() FROM PUBLIC;
GRANT ALL ON FUNCTION gscode_guard.check_size() TO "app-22.prod-admin";


--
-- Name: TABLE article_favorites; Type: ACL; Schema: public; Owner: app-22.prod-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.article_favorites TO "app-22.prod-write";
GRANT SELECT ON TABLE public.article_favorites TO "app-22.prod-rw";


--
-- Name: TABLE flyway_schema_history; Type: ACL; Schema: public; Owner: app-22.prod-admin
--

GRANT INSERT,DELETE,UPDATE ON TABLE public.flyway_schema_history TO "app-22.prod-write";
GRANT SELECT ON TABLE public.flyway_schema_history TO "app-22.prod-rw";


--
-- Name: DEFAULT PRIVILEGES FOR SEQUENCES; Type: DEFAULT ACL; Schema: public; Owner: app-22.prod-admin
--

ALTER DEFAULT PRIVILEGES FOR ROLE "app-22.prod-admin" IN SCHEMA public GRANT SELECT,USAGE ON SEQUENCES TO "app-22.prod-write";


--
-- Name: DEFAULT PRIVILEGES FOR TABLES; Type: DEFAULT ACL; Schema: public; Owner: app-22.prod-admin
--

ALTER DEFAULT PRIVILEGES FOR ROLE "app-22.prod-admin" IN SCHEMA public GRANT INSERT,DELETE,UPDATE ON TABLES TO "app-22.prod-write";
ALTER DEFAULT PRIVILEGES FOR ROLE "app-22.prod-admin" IN SCHEMA public GRANT SELECT ON TABLES TO "app-22.prod-rw";


--
-- PostgreSQL database dump complete
--

\unrestrict JV0IzBsxLEvGdDnaweqahYVcpNLpDAl7IU2fa1JhIFS42RrAgerpAxMahMXNqED

