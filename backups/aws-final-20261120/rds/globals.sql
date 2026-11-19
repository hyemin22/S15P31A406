--
-- PostgreSQL database cluster dump
--

\restrict T3PA1tqyAfCBv79hadYjrcsUbOYC1BrNDjfv6jDm5lAWUptvhm6RRngLMEu9RwH

SET default_transaction_read_only = off;

SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;

--
-- Roles
--

CREATE ROLE "app-22.dev-admin";
ALTER ROLE "app-22.dev-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-22.dev-rw";
ALTER ROLE "app-22.dev-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 3;
CREATE ROLE "app-22.dev-write";
ALTER ROLE "app-22.dev-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-22.prod-admin";
ALTER ROLE "app-22.prod-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-22.prod-rw";
ALTER ROLE "app-22.prod-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 3;
CREATE ROLE "app-22.prod-write";
ALTER ROLE "app-22.prod-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-26.dev-admin";
ALTER ROLE "app-26.dev-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-26.dev-rw";
ALTER ROLE "app-26.dev-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 3;
CREATE ROLE "app-26.dev-write";
ALTER ROLE "app-26.dev-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-26.prod-admin";
ALTER ROLE "app-26.prod-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-26.prod-rw";
ALTER ROLE "app-26.prod-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-26.prod-write";
ALTER ROLE "app-26.prod-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-28.dev-admin";
ALTER ROLE "app-28.dev-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-28.dev-rw";
ALTER ROLE "app-28.dev-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 3;
CREATE ROLE "app-28.dev-write";
ALTER ROLE "app-28.dev-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-28.prod-admin";
ALTER ROLE "app-28.prod-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-28.prod-rw";
ALTER ROLE "app-28.prod-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-28.prod-write";
ALTER ROLE "app-28.prod-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-29.dev-admin";
ALTER ROLE "app-29.dev-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-29.dev-rw";
ALTER ROLE "app-29.dev-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-29.dev-write";
ALTER ROLE "app-29.dev-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-29.prod-admin";
ALTER ROLE "app-29.prod-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-29.prod-rw";
ALTER ROLE "app-29.prod-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-29.prod-write";
ALTER ROLE "app-29.prod-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-30.dev-admin";
ALTER ROLE "app-30.dev-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-30.dev-rw";
ALTER ROLE "app-30.dev-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-30.dev-write";
ALTER ROLE "app-30.dev-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-30.prod-admin";
ALTER ROLE "app-30.prod-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-30.prod-rw";
ALTER ROLE "app-30.prod-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-30.prod-write";
ALTER ROLE "app-30.prod-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-33.dev-admin";
ALTER ROLE "app-33.dev-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-33.dev-rw";
ALTER ROLE "app-33.dev-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-33.dev-write";
ALTER ROLE "app-33.dev-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE "app-33.prod-admin";
ALTER ROLE "app-33.prod-admin" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 4;
CREATE ROLE "app-33.prod-rw";
ALTER ROLE "app-33.prod-rw" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5;
CREATE ROLE "app-33.prod-write";
ALTER ROLE "app-33.prod-write" WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE gscode_admin;
ALTER ROLE gscode_admin WITH NOSUPERUSER INHERIT CREATEROLE CREATEDB LOGIN NOREPLICATION NOBYPASSRLS VALID UNTIL 'infinity';
CREATE ROLE gscode_app;
ALTER ROLE gscode_app WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB LOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE gscode_app_provisioner;
ALTER ROLE gscode_app_provisioner WITH NOSUPERUSER INHERIT CREATEROLE CREATEDB LOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE gscode_data_owner;
ALTER ROLE gscode_data_owner WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_ad;
ALTER ROLE rds_ad WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_extension;
ALTER ROLE rds_extension WITH NOSUPERUSER NOINHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_iam;
ALTER ROLE rds_iam WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_password;
ALTER ROLE rds_password WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_pgaudit;
ALTER ROLE rds_pgaudit WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_replication;
ALTER ROLE rds_replication WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_reserved;
ALTER ROLE rds_reserved WITH NOSUPERUSER NOINHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rds_superuser;
ALTER ROLE rds_superuser WITH NOSUPERUSER INHERIT NOCREATEROLE NOCREATEDB NOLOGIN NOREPLICATION NOBYPASSRLS;
CREATE ROLE rdsadmin;
ALTER ROLE rdsadmin WITH SUPERUSER INHERIT CREATEROLE CREATEDB LOGIN REPLICATION BYPASSRLS VALID UNTIL 'infinity';

--
-- User Configurations
--

--
-- User Config "app-22.dev-admin"
--

ALTER ROLE "app-22.dev-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-22.dev-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-22.dev-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-22.dev-rw"
--

ALTER ROLE "app-22.dev-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-22.dev-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-22.dev-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-22.dev-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-22.prod-admin"
--

ALTER ROLE "app-22.prod-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-22.prod-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-22.prod-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-22.prod-rw"
--

ALTER ROLE "app-22.prod-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-22.prod-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-22.prod-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-22.prod-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-26.dev-admin"
--

ALTER ROLE "app-26.dev-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-26.dev-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-26.dev-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-26.dev-rw"
--

ALTER ROLE "app-26.dev-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-26.dev-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-26.dev-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-26.dev-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-26.prod-admin"
--

ALTER ROLE "app-26.prod-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-26.prod-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-26.prod-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-26.prod-rw"
--

ALTER ROLE "app-26.prod-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-26.prod-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-26.prod-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-26.prod-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-28.dev-admin"
--

ALTER ROLE "app-28.dev-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-28.dev-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-28.dev-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-28.dev-rw"
--

ALTER ROLE "app-28.dev-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-28.dev-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-28.dev-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-28.dev-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-28.prod-admin"
--

ALTER ROLE "app-28.prod-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-28.prod-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-28.prod-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-28.prod-rw"
--

ALTER ROLE "app-28.prod-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-28.prod-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-28.prod-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-28.prod-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-29.dev-admin"
--

ALTER ROLE "app-29.dev-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-29.dev-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-29.dev-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-29.dev-rw"
--

ALTER ROLE "app-29.dev-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-29.dev-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-29.dev-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-29.dev-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-29.prod-admin"
--

ALTER ROLE "app-29.prod-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-29.prod-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-29.prod-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-29.prod-rw"
--

ALTER ROLE "app-29.prod-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-29.prod-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-29.prod-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-29.prod-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-30.dev-admin"
--

ALTER ROLE "app-30.dev-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-30.dev-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-30.dev-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-30.dev-rw"
--

ALTER ROLE "app-30.dev-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-30.dev-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-30.dev-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-30.dev-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-30.prod-admin"
--

ALTER ROLE "app-30.prod-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-30.prod-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-30.prod-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-30.prod-rw"
--

ALTER ROLE "app-30.prod-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-30.prod-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-30.prod-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-30.prod-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-33.dev-admin"
--

ALTER ROLE "app-33.dev-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-33.dev-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-33.dev-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-33.dev-rw"
--

ALTER ROLE "app-33.dev-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-33.dev-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-33.dev-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-33.dev-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "app-33.prod-admin"
--

ALTER ROLE "app-33.prod-admin" SET temp_file_limit TO '512MB';
ALTER ROLE "app-33.prod-admin" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-33.prod-admin" SET "pgaudit.log" TO 'ddl, write, role';

--
-- User Config "app-33.prod-rw"
--

ALTER ROLE "app-33.prod-rw" SET statement_timeout TO '30s';
ALTER ROLE "app-33.prod-rw" SET temp_file_limit TO '256MB';
ALTER ROLE "app-33.prod-rw" SET log_min_duration_statement TO '1s';
ALTER ROLE "app-33.prod-rw" SET "pgaudit.log" TO 'ddl, role';

--
-- User Config "gscode_app_provisioner"
--

ALTER ROLE gscode_app_provisioner SET createrole_self_grant TO 'set';

--
-- User Config "rdsadmin"
--

ALTER ROLE rdsadmin SET "TimeZone" TO 'utc';
ALTER ROLE rdsadmin SET log_statement TO 'all';
ALTER ROLE rdsadmin SET log_min_error_statement TO 'debug5';
ALTER ROLE rdsadmin SET log_min_messages TO 'panic';
ALTER ROLE rdsadmin SET exit_on_error TO '0';
ALTER ROLE rdsadmin SET statement_timeout TO '0';
ALTER ROLE rdsadmin SET role TO 'rdsadmin';
ALTER ROLE rdsadmin SET "auto_explain.log_min_duration" TO '-1';
ALTER ROLE rdsadmin SET temp_file_limit TO '-1';
ALTER ROLE rdsadmin SET search_path TO 'pg_catalog';
ALTER ROLE rdsadmin SET synchronous_commit TO 'local';
ALTER ROLE rdsadmin SET default_tablespace TO '';
ALTER ROLE rdsadmin SET stats_fetch_consistency TO 'snapshot';
ALTER ROLE rdsadmin SET idle_session_timeout TO '0';
ALTER ROLE rdsadmin SET "pg_hint_plan.enable_hint" TO 'off';
ALTER ROLE rdsadmin SET default_transaction_read_only TO 'off';


--
-- Role memberships
--

GRANT "app-22.dev-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-22.dev-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-22.dev-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-22.dev-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-22.dev-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-22.dev-write" TO "app-22.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-22.dev-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-22.prod-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-22.prod-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-22.prod-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-22.prod-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-22.prod-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-22.prod-write" TO "app-22.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-22.prod-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-26.dev-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-26.dev-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-26.dev-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-26.dev-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-26.dev-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-26.dev-write" TO "app-26.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-26.dev-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-26.prod-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-26.prod-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-26.prod-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-26.prod-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-26.prod-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-26.prod-write" TO "app-26.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-26.prod-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-28.dev-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-28.dev-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-28.dev-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-28.dev-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-28.dev-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-28.dev-write" TO "app-28.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-28.dev-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-28.prod-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-28.prod-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-28.prod-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-28.prod-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-28.prod-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-28.prod-write" TO "app-28.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-28.prod-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-29.dev-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-29.dev-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-29.dev-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-29.dev-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-29.dev-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-29.dev-write" TO "app-29.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-29.dev-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-29.prod-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-29.prod-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-29.prod-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-29.prod-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-29.prod-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-29.prod-write" TO "app-29.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-29.prod-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-30.dev-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-30.dev-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-30.dev-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-30.dev-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-30.dev-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-30.dev-write" TO "app-30.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-30.dev-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-30.prod-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-30.prod-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-30.prod-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-30.prod-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-30.prod-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-30.prod-write" TO "app-30.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-30.prod-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-33.dev-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-33.dev-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-33.dev-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-33.dev-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-33.dev-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-33.dev-write" TO "app-33.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-33.dev-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-33.prod-admin" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-33.prod-admin" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-33.prod-rw" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-33.prod-rw" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT "app-33.prod-write" TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT FALSE, SET FALSE GRANTED BY rdsadmin;
GRANT "app-33.prod-write" TO "app-33.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT "app-33.prod-write" TO gscode_app_provisioner WITH INHERIT FALSE GRANTED BY gscode_app_provisioner;
GRANT gscode_app TO gscode_admin WITH INHERIT TRUE GRANTED BY rdsadmin;
GRANT gscode_data_owner TO gscode_admin WITH INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_checkpoint TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_create_subscription TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_monitor TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_read_all_data TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_read_all_stats TO gscode_app WITH INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_signal_backend TO gscode_app_provisioner WITH INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_signal_backend TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_use_reserved_connections TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT pg_write_all_data TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT rds_iam TO gscode_app_provisioner WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT rds_iam TO "app-22.dev-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-22.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-22.prod-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-22.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-26.dev-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-26.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-26.prod-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-26.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-28.dev-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-28.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-28.prod-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-28.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-29.dev-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-29.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-29.prod-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-29.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-30.dev-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-30.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-30.prod-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-30.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-33.dev-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-33.dev-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-33.prod-admin" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_iam TO "app-33.prod-rw" WITH INHERIT TRUE GRANTED BY gscode_app_provisioner;
GRANT rds_password TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT rds_replication TO rds_superuser WITH ADMIN OPTION, INHERIT TRUE GRANTED BY rdsadmin;
GRANT rds_superuser TO gscode_admin WITH INHERIT TRUE GRANTED BY rdsadmin;


--
-- Role privileges on configuration parameters
--

REVOKE ALL ON PARAMETER log_min_duration_statement FROM rdsadmin;
SET SESSION AUTHORIZATION rds_superuser;
GRANT ALL ON PARAMETER log_min_duration_statement TO rds_superuser;
RESET SESSION AUTHORIZATION;
SET SESSION AUTHORIZATION rds_superuser;
GRANT SET ON PARAMETER log_min_duration_statement TO gscode_app_provisioner;
RESET SESSION AUTHORIZATION;
REVOKE ALL ON PARAMETER "pgaudit.log" FROM rdsadmin;
SET SESSION AUTHORIZATION rds_superuser;
GRANT ALL ON PARAMETER "pgaudit.log" TO rds_superuser;
RESET SESSION AUTHORIZATION;
SET SESSION AUTHORIZATION rds_superuser;
GRANT SET ON PARAMETER "pgaudit.log" TO gscode_app_provisioner;
RESET SESSION AUTHORIZATION;
REVOKE ALL ON PARAMETER temp_file_limit FROM rdsadmin;
SET SESSION AUTHORIZATION rds_superuser;
GRANT ALL ON PARAMETER temp_file_limit TO rds_superuser;
RESET SESSION AUTHORIZATION;
SET SESSION AUTHORIZATION rds_superuser;
GRANT SET ON PARAMETER temp_file_limit TO gscode_app_provisioner;
RESET SESSION AUTHORIZATION;


--
-- Tablespaces
--

CREATE TABLESPACE rds_temp_tablespace OWNER rds_superuser LOCATION '/rdsdbdata/tmp/rds_temp_tablespace';
GRANT ALL ON TABLESPACE rds_temp_tablespace TO PUBLIC;


\unrestrict T3PA1tqyAfCBv79hadYjrcsUbOYC1BrNDjfv6jDm5lAWUptvhm6RRngLMEu9RwH

--
-- PostgreSQL database cluster dump complete
--

