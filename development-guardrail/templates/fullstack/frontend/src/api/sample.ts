import { apiGet } from '@/lib/api'

export interface Sample {
  sampleId: number
  name: string
  description: string
}

export function fetchSamples(): Promise<Sample[]> {
  return apiGet<Sample[]>('/v1/samples')
}
