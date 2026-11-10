# 앱 Namespace 격리 NetworkPolicy(S15P31A406-562)에 넣을 앱 DB 대역을 조립합니다. bootstrap.sh가 source해서 씁니다.
#
# app_db_cidrs <aws ec2 describe-subnets --output text 출력>
#   RDS DB 서브넷 그룹 서브넷의 CidrBlock(공백·탭·줄바꿈으로 나뉨)을 쉼표로 이어 출력합니다.
#   비어 있거나 IPv4 CIDR이 아닌 값이 있으면 이유를 stderr에 쓰고 실패합니다. 대역이 없으면 앱 pod가 앱 DB에 연결하지 못하기 때문입니다.
app_db_cidrs() {
  local raw=${1//$'\r'/ } cidr result=
  for cidr in $raw; do
    if ! [[ $cidr =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}/([0-9]|[12][0-9]|3[0-2])$ ]]; then
      echo "RDS DB 서브넷 대역이 IPv4 CIDR이 아닙니다: '$cidr'" >&2
      return 1
    fi
    result=${result:+$result,}$cidr
  done
  if [ -z "$result" ]; then
    echo "RDS DB 서브넷 대역을 읽지 못했습니다. 앱 NetworkPolicy에 DB 대역이 없으면 앱 pod가 앱 DB에 연결하지 못합니다." >&2
    return 1
  fi
  printf '%s\n' "$result"
}
