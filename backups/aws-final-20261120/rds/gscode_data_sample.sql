--
-- PostgreSQL database dump
--

\restrict cFRVzL66XJiPSIcq8IjYznGWLIG6SVoqA7q3VgH9Pww1hoCbsD7CLashifhvWMd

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
-- Name: gscode_data_sample; Type: DATABASE; Schema: -; Owner: gscode_data_owner
--

CREATE DATABASE gscode_data_sample WITH TEMPLATE = template0 ENCODING = 'UTF8' LOCALE_PROVIDER = libc LOCALE = 'en_US.UTF-8';


ALTER DATABASE gscode_data_sample OWNER TO gscode_data_owner;

\unrestrict cFRVzL66XJiPSIcq8IjYznGWLIG6SVoqA7q3VgH9Pww1hoCbsD7CLashifhvWMd
\connect gscode_data_sample
\restrict cFRVzL66XJiPSIcq8IjYznGWLIG6SVoqA7q3VgH9Pww1hoCbsD7CLashifhvWMd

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
-- Name: public; Type: SCHEMA; Schema: -; Owner: gscode_data_owner
--

-- *not* creating schema, since initdb creates it


ALTER SCHEMA public OWNER TO gscode_data_owner;

SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: crude_import_monthly; Type: TABLE; Schema: public; Owner: gscode_data_owner
--

CREATE TABLE public.crude_import_monthly (
    import_month date NOT NULL,
    country_code character(2) NOT NULL,
    origin_country character varying(50) NOT NULL,
    crude_grade character varying(50) NOT NULL,
    volume_kbbl numeric(10,1) NOT NULL,
    avg_price_usd_per_bbl numeric(6,2) NOT NULL,
    amount_kusd numeric(12,1) NOT NULL
);


ALTER TABLE public.crude_import_monthly OWNER TO gscode_data_owner;

--
-- Name: TABLE crude_import_monthly; Type: COMMENT; Schema: public; Owner: gscode_data_owner
--

COMMENT ON TABLE public.crude_import_monthly IS '개발용 샘플(지어낸 값). 2026-05~10, 6개 원유';


--
-- Name: refinery_unit_daily; Type: TABLE; Schema: public; Owner: gscode_data_owner
--

CREATE TABLE public.refinery_unit_daily (
    operation_date date NOT NULL,
    plant_code character varying(10) NOT NULL,
    plant_name character varying(50) NOT NULL,
    unit_code character varying(10) NOT NULL,
    unit_name character varying(50) NOT NULL,
    capacity_bpd integer NOT NULL,
    throughput_bbl integer NOT NULL,
    utilization_pct numeric(5,1) NOT NULL,
    status character varying(20) NOT NULL
);


ALTER TABLE public.refinery_unit_daily OWNER TO gscode_data_owner;

--
-- Name: TABLE refinery_unit_daily; Type: COMMENT; Schema: public; Owner: gscode_data_owner
--

COMMENT ON TABLE public.refinery_unit_daily IS '개발용 샘플(지어낸 값). 2026-10-01~10-14, 2개 공장 7개 공정';


--
-- Name: station_master; Type: TABLE; Schema: public; Owner: gscode_data_owner
--

CREATE TABLE public.station_master (
    station_id character varying(10) NOT NULL,
    station_name character varying(100) NOT NULL,
    region character varying(20) NOT NULL,
    city character varying(30) NOT NULL,
    operation_type character varying(10) NOT NULL,
    is_self boolean NOT NULL,
    has_ev_charger boolean NOT NULL,
    has_car_wash boolean NOT NULL,
    pump_count smallint NOT NULL,
    opened_on date NOT NULL,
    status character varying(10) NOT NULL
);


ALTER TABLE public.station_master OWNER TO gscode_data_owner;

--
-- Name: TABLE station_master; Type: COMMENT; Schema: public; Owner: gscode_data_owner
--

COMMENT ON TABLE public.station_master IS '개발용 샘플(지어낸 값). 주유소 12곳';


--
-- Data for Name: crude_import_monthly; Type: TABLE DATA; Schema: public; Owner: gscode_data_owner
--

COPY public.crude_import_monthly (import_month, country_code, origin_country, crude_grade, volume_kbbl, avg_price_usd_per_bbl, amount_kusd) FROM stdin;
2026-05-01	SA	사우디아라비아	Arab Light	8001.1	81.34	650809.5
2026-05-01	KW	쿠웨이트	Kuwait Export	3360.7	78.24	262941.2
2026-05-01	AE	아랍에미리트	Murban	2680.0	82.51	221126.8
2026-05-01	IQ	이라크	Basrah Medium	3250.8	76.96	250181.6
2026-05-01	US	미국	WTI Midland	2061.0	72.03	148453.8
2026-05-01	KZ	카자흐스탄	CPC Blend	1122.9	76.60	86014.1
2026-06-01	SA	사우디아라비아	Arab Light	10458.6	80.63	843276.9
2026-06-01	KW	쿠웨이트	Kuwait Export	3216.5	79.05	254264.3
2026-06-01	AE	아랍에미리트	Murban	3529.6	76.57	270261.5
2026-06-01	IQ	이라크	Basrah Medium	4027.1	72.38	291481.5
2026-06-01	US	미국	WTI Midland	2315.7	76.71	177637.3
2026-06-01	KZ	카자흐스탄	CPC Blend	1352.5	76.95	104074.9
2026-07-01	SA	사우디아라비아	Arab Light	7977.1	78.34	624926.0
2026-07-01	KW	쿠웨이트	Kuwait Export	3594.8	76.30	274283.2
2026-07-01	AE	아랍에미리트	Murban	3421.7	78.81	269664.2
2026-07-01	IQ	이라크	Basrah Medium	4196.9	76.22	319887.7
2026-07-01	US	미국	WTI Midland	1771.7	74.04	131176.7
2026-07-01	KZ	카자흐스탄	CPC Blend	1414.1	70.61	99849.6
2026-08-01	SA	사우디아라비아	Arab Light	9159.3	78.31	717264.8
2026-08-01	KW	쿠웨이트	Kuwait Export	3503.6	74.52	261088.3
2026-08-01	AE	아랍에미리트	Murban	3400.4	83.27	283151.3
2026-08-01	IQ	이라크	Basrah Medium	2856.2	74.42	212558.4
2026-08-01	US	미국	WTI Midland	2334.4	76.11	177671.2
2026-08-01	KZ	카자흐스탄	CPC Blend	1186.3	69.20	82092.0
2026-09-01	SA	사우디아라비아	Arab Light	9276.1	80.14	743386.7
2026-09-01	KW	쿠웨이트	Kuwait Export	3780.2	72.98	275879.0
2026-09-01	AE	아랍에미리트	Murban	2915.5	80.43	234493.7
2026-09-01	IQ	이라크	Basrah Medium	3486.6	75.71	263970.5
2026-09-01	US	미국	WTI Midland	1997.7	73.07	145971.9
2026-09-01	KZ	카자흐스탄	CPC Blend	992.7	69.57	69062.1
2026-10-01	SA	사우디아라비아	Arab Light	9081.7	80.32	729442.1
2026-10-01	KW	쿠웨이트	Kuwait Export	3682.4	73.79	271724.3
2026-10-01	AE	아랍에미리트	Murban	3583.7	76.88	275514.9
2026-10-01	IQ	이라크	Basrah Medium	3854.4	73.26	282373.3
2026-10-01	US	미국	WTI Midland	1782.7	75.74	135021.7
2026-10-01	KZ	카자흐스탄	CPC Blend	1003.1	69.84	70056.5
\.


--
-- Data for Name: refinery_unit_daily; Type: TABLE DATA; Schema: public; Owner: gscode_data_owner
--

COPY public.refinery_unit_daily (operation_date, plant_code, plant_name, unit_code, unit_name, capacity_bpd, throughput_bbl, utilization_pct, status) FROM stdin;
2026-10-01	P1	제1공장	CDU	상압 증류	300000	248400	82.8	RUNNING
2026-10-01	P1	제1공장	RFCC	중질유 유동상 분해	90000	83790	93.1	RUNNING
2026-10-01	P1	제1공장	HCK	수소 첨가 분해	60000	49620	82.7	RUNNING
2026-10-01	P1	제1공장	REF	접촉 개질	45000	41535	92.3	RUNNING
2026-10-01	P2	제2공장	CDU	상압 증류	250000	228250	91.3	RUNNING
2026-10-01	P2	제2공장	VDU	감압 증류	120000	106320	88.6	RUNNING
2026-10-01	P2	제2공장	HDS	수소 탈황	80000	71760	89.7	RUNNING
2026-10-02	P1	제1공장	CDU	상압 증류	300000	283200	94.4	RUNNING
2026-10-02	P1	제1공장	RFCC	중질유 유동상 분해	90000	76680	85.2	RUNNING
2026-10-02	P1	제1공장	HCK	수소 첨가 분해	60000	58080	96.8	RUNNING
2026-10-02	P1	제1공장	REF	접촉 개질	45000	41040	91.2	RUNNING
2026-10-02	P2	제2공장	CDU	상압 증류	250000	215750	86.3	RUNNING
2026-10-02	P2	제2공장	VDU	감압 증류	120000	99480	82.9	RUNNING
2026-10-02	P2	제2공장	HDS	수소 탈황	80000	66720	83.4	RUNNING
2026-10-03	P1	제1공장	CDU	상압 증류	300000	248400	82.8	RUNNING
2026-10-03	P1	제1공장	RFCC	중질유 유동상 분해	90000	87120	96.8	RUNNING
2026-10-03	P1	제1공장	HCK	수소 첨가 분해	60000	54720	91.2	RUNNING
2026-10-03	P1	제1공장	REF	접촉 개질	45000	40275	89.5	RUNNING
2026-10-03	P2	제2공장	CDU	상압 증류	250000	236000	94.4	RUNNING
2026-10-03	P2	제2공장	VDU	감압 증류	120000	106920	89.1	RUNNING
2026-10-03	P2	제2공장	HDS	수소 탈황	80000	70560	88.2	RUNNING
2026-10-04	P1	제1공장	CDU	상압 증류	300000	264300	88.1	RUNNING
2026-10-04	P1	제1공장	RFCC	중질유 유동상 분해	90000	79650	88.5	RUNNING
2026-10-04	P1	제1공장	HCK	수소 첨가 분해	60000	55140	91.9	RUNNING
2026-10-04	P1	제1공장	REF	접촉 개질	45000	40905	90.9	RUNNING
2026-10-04	P2	제2공장	CDU	상압 증류	250000	210000	84.0	RUNNING
2026-10-04	P2	제2공장	VDU	감압 증류	120000	101160	84.3	RUNNING
2026-10-04	P2	제2공장	HDS	수소 탈황	80000	76480	95.6	RUNNING
2026-10-05	P1	제1공장	CDU	상압 증류	300000	280500	93.5	RUNNING
2026-10-05	P1	제1공장	RFCC	중질유 유동상 분해	90000	76410	84.9	RUNNING
2026-10-05	P1	제1공장	HCK	수소 첨가 분해	60000	56040	93.4	RUNNING
2026-10-05	P1	제1공장	REF	접촉 개질	45000	38025	84.5	RUNNING
2026-10-05	P2	제2공장	CDU	상압 증류	250000	237250	94.9	RUNNING
2026-10-05	P2	제2공장	VDU	감압 증류	120000	107520	89.6	RUNNING
2026-10-05	P2	제2공장	HDS	수소 탈황	80000	71200	89.0	RUNNING
2026-10-06	P1	제1공장	CDU	상압 증류	300000	288000	96.0	RUNNING
2026-10-06	P1	제1공장	RFCC	중질유 유동상 분해	90000	85680	95.2	RUNNING
2026-10-06	P1	제1공장	HCK	수소 첨가 분해	60000	54120	90.2	RUNNING
2026-10-06	P1	제1공장	REF	접촉 개질	45000	38430	85.4	RUNNING
2026-10-06	P2	제2공장	CDU	상압 증류	250000	239500	95.8	RUNNING
2026-10-06	P2	제2공장	VDU	감압 증류	120000	108000	90.0	RUNNING
2026-10-06	P2	제2공장	HDS	수소 탈황	80000	67120	83.9	RUNNING
2026-10-07	P1	제1공장	CDU	상압 증류	300000	250500	83.5	RUNNING
2026-10-07	P1	제1공장	RFCC	중질유 유동상 분해	90000	76950	85.5	RUNNING
2026-10-07	P1	제1공장	HCK	수소 첨가 분해	60000	55800	93.0	RUNNING
2026-10-07	P1	제1공장	REF	접촉 개질	45000	39870	88.6	RUNNING
2026-10-07	P2	제2공장	CDU	상압 증류	250000	222500	89.0	RUNNING
2026-10-07	P2	제2공장	VDU	감압 증류	120000	113760	94.8	RUNNING
2026-10-07	P2	제2공장	HDS	수소 탈황	80000	68400	85.5	RUNNING
2026-10-08	P1	제1공장	CDU	상압 증류	300000	247200	82.4	RUNNING
2026-10-08	P1	제1공장	RFCC	중질유 유동상 분해	90000	77400	86.0	RUNNING
2026-10-08	P1	제1공장	HCK	수소 첨가 분해	60000	57360	95.6	RUNNING
2026-10-08	P1	제1공장	REF	접촉 개질	45000	41670	92.6	RUNNING
2026-10-08	P2	제2공장	CDU	상압 증류	250000	235250	94.1	RUNNING
2026-10-08	P2	제2공장	VDU	감압 증류	120000	0	0.0	MAINTENANCE
2026-10-08	P2	제2공장	HDS	수소 탈황	80000	76000	95.0	RUNNING
2026-10-09	P1	제1공장	CDU	상압 증류	300000	271800	90.6	RUNNING
2026-10-09	P1	제1공장	RFCC	중질유 유동상 분해	90000	77670	86.3	RUNNING
2026-10-09	P1	제1공장	HCK	수소 첨가 분해	60000	53280	88.8	RUNNING
2026-10-09	P1	제1공장	REF	접촉 개질	45000	43605	96.9	RUNNING
2026-10-09	P2	제2공장	CDU	상압 증류	250000	216750	86.7	RUNNING
2026-10-09	P2	제2공장	VDU	감압 증류	120000	0	0.0	MAINTENANCE
2026-10-09	P2	제2공장	HDS	수소 탈황	80000	72560	90.7	RUNNING
2026-10-10	P1	제1공장	CDU	상압 증류	300000	280800	93.6	RUNNING
2026-10-10	P1	제1공장	RFCC	중질유 유동상 분해	90000	83160	92.4	RUNNING
2026-10-10	P1	제1공장	HCK	수소 첨가 분해	60000	53160	88.6	RUNNING
2026-10-10	P1	제1공장	REF	접촉 개질	45000	40860	90.8	RUNNING
2026-10-10	P2	제2공장	CDU	상압 증류	250000	232750	93.1	RUNNING
2026-10-10	P2	제2공장	VDU	감압 증류	120000	0	0.0	MAINTENANCE
2026-10-10	P2	제2공장	HDS	수소 탈황	80000	71520	89.4	RUNNING
2026-10-11	P1	제1공장	CDU	상압 증류	300000	288900	96.3	RUNNING
2026-10-11	P1	제1공장	RFCC	중질유 유동상 분해	90000	76680	85.2	RUNNING
2026-10-11	P1	제1공장	HCK	수소 첨가 분해	60000	51120	85.2	RUNNING
2026-10-11	P1	제1공장	REF	접촉 개질	45000	38205	84.9	RUNNING
2026-10-11	P2	제2공장	CDU	상압 증류	250000	242500	97.0	RUNNING
2026-10-11	P2	제2공장	VDU	감압 증류	120000	108960	90.8	RUNNING
2026-10-11	P2	제2공장	HDS	수소 탈황	80000	69360	86.7	RUNNING
2026-10-12	P1	제1공장	CDU	상압 증류	300000	254400	84.8	RUNNING
2026-10-12	P1	제1공장	RFCC	중질유 유동상 분해	90000	76770	85.3	RUNNING
2026-10-12	P1	제1공장	HCK	수소 첨가 분해	60000	51540	85.9	RUNNING
2026-10-12	P1	제1공장	REF	접촉 개질	45000	38250	85.0	RUNNING
2026-10-12	P2	제2공장	CDU	상압 증류	250000	229250	91.7	RUNNING
2026-10-12	P2	제2공장	VDU	감압 증류	120000	99360	82.8	RUNNING
2026-10-12	P2	제2공장	HDS	수소 탈황	80000	72400	90.5	RUNNING
2026-10-13	P1	제1공장	CDU	상압 증류	300000	262800	87.6	RUNNING
2026-10-13	P1	제1공장	RFCC	중질유 유동상 분해	90000	79740	88.6	RUNNING
2026-10-13	P1	제1공장	HCK	수소 첨가 분해	60000	57780	96.3	RUNNING
2026-10-13	P1	제1공장	REF	접촉 개질	45000	38925	86.5	RUNNING
2026-10-13	P2	제2공장	CDU	상압 증류	250000	241250	96.5	RUNNING
2026-10-13	P2	제2공장	VDU	감압 증류	120000	98760	82.3	RUNNING
2026-10-13	P2	제2공장	HDS	수소 탈황	80000	71920	89.9	RUNNING
2026-10-14	P1	제1공장	CDU	상압 증류	300000	258000	86.0	RUNNING
2026-10-14	P1	제1공장	RFCC	중질유 유동상 분해	90000	82620	91.8	RUNNING
2026-10-14	P1	제1공장	HCK	수소 첨가 분해	60000	52560	87.6	RUNNING
2026-10-14	P1	제1공장	REF	접촉 개질	45000	36945	82.1	RUNNING
2026-10-14	P2	제2공장	CDU	상압 증류	250000	219750	87.9	RUNNING
2026-10-14	P2	제2공장	VDU	감압 증류	120000	116040	96.7	RUNNING
2026-10-14	P2	제2공장	HDS	수소 탈황	80000	70160	87.7	RUNNING
\.


--
-- Data for Name: station_master; Type: TABLE DATA; Schema: public; Owner: gscode_data_owner
--

COPY public.station_master (station_id, station_name, region, city, operation_type, is_self, has_ev_charger, has_car_wash, pump_count, opened_on, status) FROM stdin;
ST0001	샘플 강남 주유소	서울	강남구	직영	t	t	t	10	2015-03-02	OPEN
ST0002	샘플 마포 주유소	서울	마포구	자영	f	f	t	6	2009-07-15	OPEN
ST0003	샘플 송파 주유소	서울	송파구	직영	t	t	f	8	2018-11-20	OPEN
ST0004	샘플 수원 주유소	경기	수원시	자영	t	f	t	12	2012-05-08	OPEN
ST0005	샘플 성남 주유소	경기	성남시	직영	f	t	f	6	2020-01-13	OPEN
ST0006	샘플 고양 주유소	경기	고양시	자영	t	f	f	8	2011-09-30	CLOSED
ST0007	샘플 해운대 주유소	부산	해운대구	직영	t	t	t	10	2016-04-22	OPEN
ST0008	샘플 사하 주유소	부산	사하구	자영	f	f	t	4	2007-12-01	OPEN
ST0009	샘플 여수 주유소	전남	여수시	직영	t	f	t	8	2014-06-17	OPEN
ST0010	샘플 순천 주유소	전남	순천시	자영	f	t	f	6	2019-08-05	OPEN
ST0011	샘플 제주 주유소	제주	제주시	직영	t	t	t	8	2021-02-26	OPEN
ST0012	샘플 서귀포 주유소	제주	서귀포시	자영	f	f	f	4	2010-10-11	CLOSED
\.


--
-- Name: crude_import_monthly crude_import_monthly_pkey; Type: CONSTRAINT; Schema: public; Owner: gscode_data_owner
--

ALTER TABLE ONLY public.crude_import_monthly
    ADD CONSTRAINT crude_import_monthly_pkey PRIMARY KEY (import_month, country_code, crude_grade);


--
-- Name: refinery_unit_daily refinery_unit_daily_pkey; Type: CONSTRAINT; Schema: public; Owner: gscode_data_owner
--

ALTER TABLE ONLY public.refinery_unit_daily
    ADD CONSTRAINT refinery_unit_daily_pkey PRIMARY KEY (operation_date, plant_code, unit_code);


--
-- Name: station_master station_master_pkey; Type: CONSTRAINT; Schema: public; Owner: gscode_data_owner
--

ALTER TABLE ONLY public.station_master
    ADD CONSTRAINT station_master_pkey PRIMARY KEY (station_id);


--
-- Name: DATABASE gscode_data_sample; Type: ACL; Schema: -; Owner: gscode_data_owner
--

REVOKE CONNECT,TEMPORARY ON DATABASE gscode_data_sample FROM PUBLIC;
GRANT CONNECT ON DATABASE gscode_data_sample TO gscode_app_provisioner WITH GRANT OPTION;
SET SESSION AUTHORIZATION gscode_app_provisioner;
GRANT CONNECT ON DATABASE gscode_data_sample TO "app-29.dev-rw";
RESET SESSION AUTHORIZATION;


--
-- Name: SCHEMA public; Type: ACL; Schema: -; Owner: gscode_data_owner
--

REVOKE USAGE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
SET SESSION AUTHORIZATION gscode_app_provisioner;
GRANT USAGE ON SCHEMA public TO "app-29.dev-rw";
RESET SESSION AUTHORIZATION;


--
-- Name: TABLE crude_import_monthly; Type: ACL; Schema: public; Owner: gscode_data_owner
--

GRANT SELECT ON TABLE public.crude_import_monthly TO gscode_app_provisioner WITH GRANT OPTION;


--
-- Name: TABLE refinery_unit_daily; Type: ACL; Schema: public; Owner: gscode_data_owner
--

GRANT SELECT ON TABLE public.refinery_unit_daily TO gscode_app_provisioner WITH GRANT OPTION;


--
-- Name: TABLE station_master; Type: ACL; Schema: public; Owner: gscode_data_owner
--

GRANT SELECT ON TABLE public.station_master TO gscode_app_provisioner WITH GRANT OPTION;
SET SESSION AUTHORIZATION gscode_app_provisioner;
GRANT SELECT ON TABLE public.station_master TO "app-29.dev-rw";
RESET SESSION AUTHORIZATION;


--
-- Name: DEFAULT PRIVILEGES FOR TABLES; Type: DEFAULT ACL; Schema: public; Owner: gscode_data_owner
--

ALTER DEFAULT PRIVILEGES FOR ROLE gscode_data_owner IN SCHEMA public GRANT SELECT ON TABLES TO gscode_app_provisioner WITH GRANT OPTION;


--
-- PostgreSQL database dump complete
--

\unrestrict cFRVzL66XJiPSIcq8IjYznGWLIG6SVoqA7q3VgH9Pww1hoCbsD7CLashifhvWMd

