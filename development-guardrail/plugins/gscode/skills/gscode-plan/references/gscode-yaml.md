# 매니페스트(gscode.yaml) 양식

플랫폼이 읽는 파일이다. 플랫폼은 이 파일을 기준으로 데이터 권한을 주고, CI에서 선언하지 않은 데이터 접근을 막는다.

```yaml
type: frontend            # frontend | fullstack, 사용자가 고른 앱 형태

data:
  - id: station_sales_daily
    type: athena
    table: mart.sales_daily_station
    confirmed: true
  - id: direct_stations
    description: 어느 주유소가 직영인지 가려내는 기준
    table: null           # 찾지 못하면 지어내지 않고 비워 둔다
    confirmed: false
    todo: 리테일운영팀 데이터 담당자에게 직영 여부가 들어 있는 표가 있는지 확인한다
```

- 넣지 않는 값: 프로젝트 이름(플랫폼에 등록한 이름이 원본), 경로(템플릿이 고정), 빌드·테스트 명령(Jenkins가 고정), 비밀정보 값.
- 공개 범위와 리소스 한도 항목은 스키마가 확정되면 이 양식에 더한다.
