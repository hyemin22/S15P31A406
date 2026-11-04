// <x-button>처럼 전역 등록한 컴포넌트의 props를 vue-tsc가 검사하게 합니다.
import type { alert, confirm, loading, notify } from './global'

declare module 'vue' {
  export interface GlobalComponents {
    XActionBar: (typeof import('./XActionBar.vue'))['default']
    XBadge: (typeof import('./XBadge.vue'))['default']
    XBox: (typeof import('./XBox.vue'))['default']
    XButton: (typeof import('./XButton.vue'))['default']
    XButtonGroup: (typeof import('./XButtonGroup.vue'))['default']
    XCard: (typeof import('./XCard.vue'))['default']
    XCheckbox: (typeof import('./XCheckbox.vue'))['default']
    XCheckboxField: (typeof import('./XCheckboxField.vue'))['default']
    XChip: (typeof import('./XChip.vue'))['default']
    XDateTimePicker: (typeof import('./XDateTimePicker.vue'))['default']
    XDivider: (typeof import('./XDivider.vue'))['default']
    XDropHolder: (typeof import('./XDropHolder.vue'))['default']
    XDropdown: (typeof import('./XDropdown.vue'))['default']
    XFileDownloader: (typeof import('./XFileDownloader.vue'))['default']
    XFileUploader: (typeof import('./XFileUploader.vue'))['default']
    XFilterBox: (typeof import('./XFilterBox.vue'))['default']
    XFilterItem: (typeof import('./XFilterItem.vue'))['default']
    XFooter: (typeof import('./XFooter.vue'))['default']
    XForm: (typeof import('./XForm.vue'))['default']
    XFormItem: (typeof import('./XFormItem.vue'))['default']
    XHeader: (typeof import('./XHeader.vue'))['default']
    XIcon: (typeof import('./XIcon.vue'))['default']
    XIconButton: (typeof import('./XIconButton.vue'))['default']
    XInputLabel: (typeof import('./XInputLabel.vue'))['default']
    XModal: (typeof import('./XModal.vue'))['default']
    XMultiDropdown: (typeof import('./XMultiDropdown.vue'))['default']
    XPageContents: (typeof import('./XPageContents.vue'))['default']
    XPagination: (typeof import('./XPagination.vue'))['default']
    XRadio: (typeof import('./XRadio.vue'))['default']
    XRadioField: (typeof import('./XRadioField.vue'))['default']
    XSearchField: (typeof import('./XSearchField.vue'))['default']
    XSegmentButton: (typeof import('./XSegmentButton.vue'))['default']
    XSkeleton: (typeof import('./XSkeleton.vue'))['default']
    XSpinner: (typeof import('./XSpinner.vue'))['default']
    XStatusBadge: (typeof import('./XStatusBadge.vue'))['default']
    XSwitch: (typeof import('./XSwitch.vue'))['default']
    XTab: (typeof import('./XTab.vue'))['default']
    XTabBox: (typeof import('./XTabBox.vue'))['default']
    XTable: (typeof import('./XTable.vue'))['default']
    XTextArea: (typeof import('./XTextArea.vue'))['default']
    XTextField: (typeof import('./XTextField.vue'))['default']
    XToggleButton: (typeof import('./XToggleButton.vue'))['default']
    XTooltip: (typeof import('./XTooltip.vue'))['default']
    XTooltipButton: (typeof import('./XTooltipButton.vue'))['default']
  }

  export interface ComponentCustomProperties {
    $alert: typeof alert
    $confirm: typeof confirm
    $loading: typeof loading
    $toast: typeof notify
  }
}

export {}
