export default {
  attrs: [
    { type: 'Title', label: '基础配置', key: 'basic' },
    { type: 'Switch', label: '缩放', name: 'showZoom' },
    { type: 'Switch', label: '提示框', name: 'showTooltip' },
    { type: 'Switch', label: '标注线', name: 'showMark' },
    { type: 'Title', label: '字段映射', key: 'dataMap' },
    // 先定数据数组，再定 X 轴字段（X 轴的候选来自数据行的字段）
    {
      type: 'function',
      key: 'dataField',
      rendererName: 'ResponseFieldSelect',
      props: { field: 'dataField' },
      help: '接口返回中承载数据数组的字段名：表格的行、图表系列的数值与 X 轴都取自这个数组。示例：返回 { "list": [...] } 时选 list。',
    },
    {
      type: 'function',
      key: 'xField',
      rendererName: 'ResponseFieldSelect',
      props: { field: 'xField' },
      help: 'X 轴取数据行里的哪个字段。候选来自接口返回的数据行；留空则沿用「图表数据」下方配置的固定 X 轴。',
    },
    {
      type: 'Input',
      label: '固定 X 轴',
      name: 'xAxis',
      props: { placeholder: '1月, 2月, 3月' },
      help: '未配置「X轴字段」时使用的类目轴，逗号分隔；配置了字段则按数据行取值。',
    },
    // 字段名下拉 + 接口返回只读预览：生效条件、键的取值、当前显隐状态都在控件里说明
    {
      type: 'function',
      key: 'configField',
      rendererName: 'ConfigFieldEditor',
      props: { target: 'chart' },
      help: '接口返回中承载「数据项显隐」的字段名。它的值是对象，键取系列的「数据字段」：{ "字段名": { "visible": false } } 表示隐藏，未出现的保持显示。留空不启用。',
    },
    { type: 'Title', label: '图表数据', key: 'grids' },
    { type: 'function', key: 'gridEditor', rendererName: 'ChartGridEditor' },
  ],
  config: {
    props: {
      showZoom: true,
      showTooltip: true,
      showMark: false,
      xAxis: '1月, 2月, 3月, 4月, 5月',
      xField: '',
      dataField: '',
      configField: '',
      gridsScript: '',
      gridsScriptEnabled: true,
      grids: [],
    },
    style: { height: '400px', padding: '20px', backgroundColor: 'var(--background-color)', borderRadius: '4px' },
  },
};
