// GSC X 컴포넌트 묶음. main.ts에서 app.use(XComponents)로 등록하면 화면에서 <x-button>처럼 씁니다.
// 원본은 deployment/frontend/src/components/x이고, scripts/sync-x-components.mjs로 다른 프론트에 복사합니다.
import type { App, Component } from 'vue'
import XActionBar from './XActionBar.vue'
import XBadge from './XBadge.vue'
import XBox from './XBox.vue'
import XButton from './XButton.vue'
import XButtonGroup from './XButtonGroup.vue'
import XCard from './XCard.vue'
import XCheckbox from './XCheckbox.vue'
import XCheckboxField from './XCheckboxField.vue'
import XChip from './XChip.vue'
import XDateTimePicker from './XDateTimePicker.vue'
import XDivider from './XDivider.vue'
import XDropHolder from './XDropHolder.vue'
import XDropdown from './XDropdown.vue'
import XFileDownloader from './XFileDownloader.vue'
import XFileUploader from './XFileUploader.vue'
import XFilterBox from './XFilterBox.vue'
import XFilterItem from './XFilterItem.vue'
import XFooter from './XFooter.vue'
import XForm from './XForm.vue'
import XFormItem from './XFormItem.vue'
import XGlobalLayer from './XGlobalLayer.vue'
import XHeader from './XHeader.vue'
import XIcon from './XIcon.vue'
import XIconButton from './XIconButton.vue'
import XInputLabel from './XInputLabel.vue'
import XModal from './XModal.vue'
import XMultiDropdown from './XMultiDropdown.vue'
import XPageContents from './XPageContents.vue'
import XPagination from './XPagination.vue'
import XRadio from './XRadio.vue'
import XRadioField from './XRadioField.vue'
import XSearchField from './XSearchField.vue'
import XSegmentButton from './XSegmentButton.vue'
import XSkeleton from './XSkeleton.vue'
import XSpinner from './XSpinner.vue'
import XStatusBadge from './XStatusBadge.vue'
import XSwitch from './XSwitch.vue'
import XTab from './XTab.vue'
import XTabBox from './XTabBox.vue'
import XTable from './XTable.vue'
import XTextArea from './XTextArea.vue'
import XTextField from './XTextField.vue'
import XToggleButton from './XToggleButton.vue'
import XTooltip from './XTooltip.vue'
import XTooltipButton from './XTooltipButton.vue'
import { alert, confirm, loading, notify, registerGlobalLayer } from './global'

export const X_COMPONENTS: Record<string, Component> = {
  XActionBar,
  XBadge,
  XBox,
  XButton,
  XButtonGroup,
  XCard,
  XCheckbox,
  XCheckboxField,
  XChip,
  XDateTimePicker,
  XDivider,
  XDropHolder,
  XDropdown,
  XFileDownloader,
  XFileUploader,
  XFilterBox,
  XFilterItem,
  XFooter,
  XForm,
  XFormItem,
  XHeader,
  XIcon,
  XIconButton,
  XInputLabel,
  XModal,
  XMultiDropdown,
  XPageContents,
  XPagination,
  XRadio,
  XRadioField,
  XSearchField,
  XSegmentButton,
  XSkeleton,
  XSpinner,
  XStatusBadge,
  XSwitch,
  XTab,
  XTabBox,
  XTable,
  XTextArea,
  XTextField,
  XToggleButton,
  XTooltip,
  XTooltipButton,
}

export const XComponents = {
  install(app: App) {
    for (const [name, component] of Object.entries(X_COMPONENTS)) app.component(name, component)
    app.config.globalProperties.$alert = alert
    app.config.globalProperties.$confirm = confirm
    app.config.globalProperties.$loading = loading
    app.config.globalProperties.$toast = notify
    registerGlobalLayer(XGlobalLayer, app)
  },
}

export { alert, confirm, loading, modal, notify, useGlobal, useModal } from './global'
export type { XModalResult } from './global'
export type {
  XBadgeColor,
  XButtonColor,
  XFileItem,
  XItem,
  XRule,
  XRules,
  XToastColor,
} from './shared'
export { formatFileSize } from './shared'
export type { XTableColumn } from './table'
export type { XDropHolderItem } from './XDropHolder.vue'
