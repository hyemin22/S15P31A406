export interface SelectionOption {
  value: string
  label: string
  description: string
}

export interface SelectionQuestion {
  title: string
  explain: string
  multiSelect: boolean
  options: SelectionOption[]
  exclusive: string[]
  selected: string[]
  custom: string
  allowCustom: boolean
}

export interface SelectionAnswer {
  selected: string[]
  custom: string
}
