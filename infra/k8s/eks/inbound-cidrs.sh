# shellcheck shell=bash
# 운영 ALB 접속 허용 대역(alb.ingress.kubernetes.io/inbound-cidrs) 값을 만듭니다(S15P31A406-389). eks/bootstrap.sh가 불러 씁니다.
# 사내 IP 대역은 Git에 두지 않고 Parameter Store <ssm_prefix>/network/allowed-cidrs(StringList)에 사람이 넣습니다.
#
# 사용법: alb_inbound_cidrs <Parameter Store 값> <보안 그룹 규칙 한도> <ALB 리스너 포트 수>
#   값은 쉼표·공백·줄바꿈으로 나눈 IPv4 CIDR(예: 203.0.113.0/24, 198.51.100.7/32)입니다. 같은 대역은 한 번만 씁니다.
#   값이 비어 있거나 0.0.0.0/0이 있으면 전체 공개(0.0.0.0/0)를 출력합니다. 실수로 모두 막히지 않게 합니다.
#   Load Balancer Controller는 대역마다 리스너 포트 수만큼 보안 그룹 규칙을 만듭니다. 그 수가 한도를 넘거나
#   형식이 틀리면 이유를 stderr에 쓰고 1을 돌려줍니다(ALB를 바꾸지 않고 bootstrap을 멈춤).
ALB_OPEN_CIDR=0.0.0.0/0

alb_inbound_cidrs() {
  local raw=$1 max_rules=$2 ports=$3
  local -a items=() cidrs=()
  local item norm seen=, open=false a b c d prefix
  IFS=$', \t\n' read -r -d '' -a items <<<"$raw" || true
  for item in ${items[@]+"${items[@]}"}; do
    [ -n "$item" ] || continue
    if [[ ! $item =~ ^([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})/([0-9]{1,2})$ ]]; then
      echo "ALB 허용 대역 형식이 틀립니다: '$item' (IPv4 CIDR, 예: 203.0.113.0/24. IP 하나는 /32)" >&2
      return 1
    fi
    a=$((10#${BASH_REMATCH[1]})) b=$((10#${BASH_REMATCH[2]})) c=$((10#${BASH_REMATCH[3]})) d=$((10#${BASH_REMATCH[4]}))
    prefix=$((10#${BASH_REMATCH[5]}))
    if ((a > 255 || b > 255 || c > 255 || d > 255 || prefix > 32)); then
      echo "ALB 허용 대역 범위가 틀립니다: '$item'" >&2
      return 1
    fi
    # 호스트 부분이 0이 아니면(예: 203.0.113.7/24) 어느 대역을 뜻했는지 알 수 없으므로 고쳐 넣게 합니다.
    if (((a << 24 | b << 16 | c << 8 | d) & ((1 << (32 - prefix)) - 1))); then
      echo "ALB 허용 대역의 호스트 부분이 0이 아닙니다: '$item' (대역 시작 주소로 적거나 /32로 적습니다)" >&2
      return 1
    fi
    norm="$a.$b.$c.$d/$prefix"
    [ "$norm" != "$ALB_OPEN_CIDR" ] || open=true
    case $seen in *,"$norm",*) continue ;; esac
    seen="$seen$norm,"
    cidrs+=("$norm")
  done
  if [ "$open" = true ] || [ ${#cidrs[@]} -eq 0 ]; then
    printf '%s\n' "$ALB_OPEN_CIDR"
    return 0
  fi
  if ((${#cidrs[@]} * ports > max_rules)); then
    echo "ALB 허용 대역 ${#cidrs[@]}개 × 포트 ${ports}개 = $((${#cidrs[@]} * ports))개 규칙이 보안 그룹 규칙 한도 ${max_rules}개를 넘습니다. 대역을 합치거나 줄입니다." >&2
    return 1
  fi
  (IFS=,; printf '%s\n' "${cidrs[*]}")
}
