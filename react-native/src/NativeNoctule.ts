import { TurboModuleRegistry, type CodegenTypes, type TurboModule } from 'react-native';

/** What the Android side offers. React Native generates its Java interface from this. */
export interface Spec extends TurboModule {
  start(id: number, method: string, args: CodegenTypes.UnsafeObject): void;
  cancel(id: number): void;
  /** JSON of `{id, type, value}`. */
  readonly onEvent: CodegenTypes.EventEmitter<string>;
}

export default TurboModuleRegistry.get<Spec>('Noctule');
