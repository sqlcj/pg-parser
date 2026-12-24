# Security Policy

## Supported Versions

Only the newest release receives security fixes. Upgrade to it before you report a
vulnerability in an older one.

## Reporting a Vulnerability

Report suspected vulnerabilities through
[GitHub private vulnerability reporting](https://github.com/sqlcj/pg-parser/security/advisories/new),
not in a public issue, pull request, or discussion.

Please include, where you can:

- the impact, such as a crash, a call that does not return, or memory that grows
  without a limit;
- the smallest SQL that shows it, and the method you called;
- the versions of pg-parser and Java.

Do not include credentials or personal data.

pg-parser contains libpg_query and PostgreSQL's parser, and runs them with Chicory. If
you do not know which of them has the problem, report it here. If it belongs to one of
them, the maintainers pass it on privately.

The maintainers answer in the private report as their time allows. No response time is
guaranteed.

A wrong tree or a wrong error message without a security impact is an ordinary bug and
belongs in a public issue.
